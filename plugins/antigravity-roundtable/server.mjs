// Roundtable meeting server: zero-dependency MCP stdio server; the meeting state lives in files under PLUGIN_DATA.
import { createInterface } from 'node:readline';
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { randomBytes } from 'node:crypto';
import { sign, SIG_PREFIX, log, STATE } from './common.mjs';
import { parseBlind } from './lib/blind-parser.mjs';

const ROOT = new URL('.', import.meta.url).pathname;
const DATA = process.env.ROUNDTABLE_DATA || join(ROOT, 'data');
// Seat agents take a model tier only: pro is Gemini's top tier, inherit is the model of the user's conversation.
const SEAT_AGENTS = { 甲: 'roundtable-seat-pro', 乙: 'roundtable-seat-inherit', 丙: 'roundtable-seat-inherit' };
const MEMBERS = ['甲', '乙', '丙'];
const REVIEWS = { 甲: '乙', 乙: '丙', 丙: '甲' }; // reviewer -> author (ring)
const STAGES = ['blind', 'review', 'response'];
const stateFile = join(STATE, 'meeting.json');
const read = f => readFileSync(join(DATA, f), 'utf8');

function load() {
  if (existsSync(stateFile)) return JSON.parse(readFileSync(stateFile, 'utf8'));
  const s = { stage: 'blind', tokens: {}, accepted: {}, attempts: {}, done: false };
  for (const stage of STAGES) for (const m of MEMBERS) s.tokens[randomBytes(6).toString('hex')] = { stage, member: m };
  save(s); return s;
}
const save = s => writeFileSync(stateFile, JSON.stringify(s, null, 1));
const tokenFor = (s, stage, member) => Object.keys(s.tokens).find(t => s.tokens[t].stage === stage && s.tokens[t].member === member);
const key = (stage, member) => `${stage}:${member}`;

function brief(s, stage, member) {
  const token = tokenFor(s, stage, member);
  const tail = `\n\n提交方式：完成后调用 submit 工具，token 填「${token}」，text 填你的完整作答原文。如果被退回，按退回原因修改后重新提交，直到被收下。`;
  let body;
  if (stage === 'blind') {
    body = `你是议员「${member}」。角色设定：${read(member + '.system.txt').trim()}\n\n${read(member + '.prompt.txt')}${tail}`;
  } else if (stage === 'review') {
    const author = REVIEWS[member];
    body = `你是议员「${member}」，现在审查议员「${author}」的盲答。独立判断，只看下面这份答案。\n\n被审查的答案：\n${s.accepted[key('blind', author)]}\n\n`
      + `作答格式：\n【审查 结果题】结论：没问题／有问题\n说明：引用答案里的事实编号说明理由。${tail}`;
  } else {
    const reviewer = Object.keys(REVIEWS).find(r => REVIEWS[r] === member);
    body = `你是议员「${member}」。下面是你先前的盲答和一位同事对它的审查，请回应。\n\n你的盲答：\n${s.accepted[key('blind', member)]}\n\n同事审查：\n${s.accepted[key('review', reviewer)]}\n\n`
      + `作答格式：\n【回应 1】承认／部分承认／坚持\n理由：……${tail}`;
  }
  const sig = sign(body);
  writeFileSync(join(STATE, `brief-${sig}.txt`), body); // measurement: lets the hook show what changed
  return `${body}\n${SIG_PREFIX}${sig}`;
}

function launchLine(s, stage, member) {
  const token = tokenFor(s, stage, member);
  const body = `你是议员「${member}」（席位 ${SEAT_AGENTS[member]}）。先调用 get_brief 工具（token 填「${token}」）取回你的完整简报，然后严格照简报去做。`;
  return `${body}\n${SIG_PREFIX}${sign(body)}`;
}

function getBrief({ token, part }) {
  const s = load(); const seat = s.tokens[token];
  if (!seat) return { text: '无效的席位令牌。', isError: true };
  if (seat.stage !== s.stage) return { text: `现在是「${s.stage}」阶段，这个令牌属于「${seat.stage}」阶段。`, isError: true };
  const parts = pages(brief(s, seat.stage, seat.member).split('\n' + SIG_PREFIX)[0]);
  const k = Math.min(Math.max(1, Number(part) || 1), parts.length);
  log('events.jsonl', { type: 'get_brief', ...seat, part: k, of: parts.length });
  const more = k < parts.length ? `\n\n【第 ${k}/${parts.length} 段，未完】接着用同一个 token、part=${k + 1} 再调用 get_brief 取下一段，全部取完再作答。` : (parts.length > 1 ? `\n\n【第 ${k}/${parts.length} 段，简报到此结束】` : '');
  return { text: parts[k - 1] + more };
}
// Antigravity saves an MCP result of roughly 10 KB or more to a file (measured 2026-12-08: 9000 B inline, 12000 B saved);
// members have no file tools, so a brief is served in pages that stay well under that.
const PAGE_BYTES = 7000;
function pages(text) {
  const out = []; let cur = '';
  for (const line of text.split('\n')) {
    const next = cur ? cur + '\n' + line : line;
    if (Buffer.byteLength(next) > PAGE_BYTES && cur) { out.push(cur); cur = line; } else cur = next;
  }
  out.push(cur); return out;
}

const lines = f => read(f).split('\n').map(l => l.trim()).filter(Boolean);

/** null when the work is accepted, else the reason it goes back to the member. */
function validate(stage, member, text) {
  if (stage === 'blind') return parseBlind(text, JSON.parse(read('outcome.json')), new Set(lines(member + '.visible.txt')), member).error;
  if (stage === 'review') return /【审查 结果题】\s*结论：\s*(没问题|有问题)/.test(text) && /说明：/.test(text) ? null : '缺少【审查 结果题】结论：没问题／有问题，或缺少“说明：”';
  return /【回应 1】\s*(承认|部分承认|坚持)/.test(text) && /理由：/.test(text) ? null : '缺少【回应 1】承认／部分承认／坚持，或缺少“理由：”';
}

function nextStep() {
  const s = load();
  if (s.done) return { action: 'done', report: join(STATE, 'report.md') };
  const stage = s.stage;
  if (!stage) return { action: 'finalize' };
  const pending = MEMBERS.filter(m => !s.accepted[key(stage, m)]);
  return { action: 'launch_members', stage, note: '为每一位议员用 invoke_subagent 启动一个子智能体：TypeName 填 agent，Prompt 填 launch 原文，一字不改。三位可以同时启动；全部结束后再调用 next_step。',
    launches: pending.map(m => ({ member: m, agent: SEAT_AGENTS[m], launch: launchLine(s, stage, m) })) };
}

function submit({ token, text }) {
  const s = load(); const seat = s.tokens[token];
  if (!seat) { log('events.jsonl', { type: 'bad_token' }); return { text: '无效的席位令牌。', isError: true }; }
  if (seat.stage !== s.stage) { log('events.jsonl', { type: 'out_of_order', seat }); return { text: `现在是「${s.stage}」阶段，不收「${seat.stage}」阶段的提交。`, isError: true }; }
  const k = key(seat.stage, seat.member);
  if (s.accepted[k]) return { text: '这份已经收下了。' };
  s.attempts[k] = (s.attempts[k] || 0) + 1;
  const error = validate(seat.stage, seat.member, String(text || ''));
  log('events.jsonl', { type: 'submit', ...seat, attempt: s.attempts[k], accepted: !error, error: error ? error.slice(0, 200) : undefined });
  if (error) { save(s); return { text: `不合格，已退回：${error}。请修改后重新提交。`, isError: true }; }
  s.accepted[k] = text;
  if (MEMBERS.every(m => s.accepted[key(s.stage, m)])) s.stage = STAGES[STAGES.indexOf(s.stage) + 1] || null;
  save(s); return { text: `已收下议员「${seat.member}」的${{ blind: '盲答', review: '审查', response: '回应' }[seat.stage]}。` };
}

const BINS = ['跌幅超过33%', '下跌11%–33%', '在±11%以内', '上涨11%–33%', '涨幅超过33%'];
function finalize() {
  const s = load();
  if (s.stage) { log('events.jsonl', { type: 'finalize_too_early', stage: s.stage }); return { text: `还不能出报告：「${s.stage}」阶段没完成。`, isError: true }; }
  const probs = MEMBERS.map(m => { const line = s.accepted[key('blind', m)].split('\n').find(l => l.includes('【结果题】')) || '';
    return BINS.map(b => { const x = line.match(new RegExp(b.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '[^0-9]{0,6}?(\\d+(?:\\.\\d+)?)\\s*%')); return x ? +x[1] : NaN; }); });
  const pooled = BINS.map((_, i) => (probs.reduce((a, p) => a + p[i], 0) / probs.length).toFixed(1));
  const report = ['# 会议报告（服务器生成）', '', '## 合并分布（盲答均值）', ...BINS.map((b, i) => `- ${b}：${pooled[i]}%`), '',
    ...MEMBERS.map(m => `## 议员「${m}」\n### 盲答\n${s.accepted[key('blind', m)]}\n### 收到的审查与回应\n${s.accepted[key('response', m)]}`)].join('\n');
  writeFileSync(join(STATE, 'report.md'), report); s.done = true; save(s); log('events.jsonl', { type: 'finalized', pooled });
  return { text: `报告已生成：${join(STATE, 'report.md')}` };
}

const tools = [
  { name: 'next_step', description: 'Ask the meeting what to do next. Always follow its instructions exactly.', inputSchema: { type: 'object', properties: {} } },
  { name: 'get_brief', description: 'Member subagents only: fetch your brief with the token from your launch line. Long briefs come in parts: call again with part=2, 3, ... until it says the brief is complete.',
    inputSchema: { type: 'object', properties: { token: { type: 'string' }, part: { type: 'number' } }, required: ['token'] } },
  { name: 'submit', description: 'Submit a member\'s work using the seat token from the brief. Only the member subagent may call this.',
    inputSchema: { type: 'object', properties: { token: { type: 'string' }, text: { type: 'string' } }, required: ['token', 'text'] } },
  { name: 'finalize', description: 'Generate the meeting report once next_step says finalize.', inputSchema: { type: 'object', properties: {} } },
];
const send = msg => process.stdout.write(JSON.stringify(msg) + '\n');
createInterface({ input: process.stdin }).on('line', line => {
  let m; try { m = JSON.parse(line); } catch { return; }
  if (m.id === undefined) return;
  if (m.method === 'initialize') return send({ jsonrpc: '2.0', id: m.id, result: { protocolVersion: m.params?.protocolVersion || '2025-06-18', capabilities: { tools: {} }, serverInfo: { name: 'roundtable', version: '0.1.0' } } });
  if (m.method === 'tools/list') return send({ jsonrpc: '2.0', id: m.id, result: { tools } });
  if (m.method === 'tools/call') {
    let r; try {
      const a = m.params.arguments || {};
      r = m.params.name === 'next_step' ? { text: JSON.stringify(nextStep(), null, 1) } : m.params.name === 'get_brief' ? getBrief(a) : m.params.name === 'submit' ? submit(a)
        : m.params.name === 'finalize' ? finalize() : { text: 'unknown tool', isError: true };
    } catch (e) { r = { text: 'server error: ' + e.message, isError: true }; log('events.jsonl', { type: 'server_error', message: e.message }); }
    return send({ jsonrpc: '2.0', id: m.id, result: { content: [{ type: 'text', text: r.text }], isError: !!r.isError } });
  }
  if (m.method === 'ping') return send({ jsonrpc: '2.0', id: m.id, result: {} });
  send({ jsonrpc: '2.0', id: m.id, error: { code: -32601, message: 'method not found' } });
});
