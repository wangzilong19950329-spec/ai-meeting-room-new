// Roundtable meeting server: zero-dependency MCP stdio server. Each meeting lives in its own directory under
// PLUGIN_DATA (meetings/<id>/), current.json names the one in progress, and nothing outside that directory is read:
// the coordinator opens a meeting with start_meeting, the program fetches the stock's daily bars and builds the
// outcome question, the market facts and each member's brief itself.
import { createInterface } from 'node:readline';
import { readFileSync, writeFileSync, existsSync, mkdirSync, appendFileSync } from 'node:fs';
import { join } from 'node:path';
import { randomBytes } from 'node:crypto';
import { sign, SIG_PREFIX, log, STATE } from './common.mjs';
import { parseBlind, javaBlank } from './lib/blind-parser.mjs';
import { blindBrief } from './lib/brief.mjs';
import { normalizeStock, fetchDailyBars, settledBars } from './lib/market-data.mjs';
import { buildPriceOutcome } from './lib/stock-facts.mjs';
import { VOLATILITY_WINDOW } from './lib/price-outcome.mjs';
import { MEMBERS, REVIEWS, STAGES, SEAT_AGENTS, SEAT_TIERS } from './lib/meeting-config.mjs';
import { buildPaneData } from './lib/pane-data.mjs';
import { participants, classify, parseResponse, parseReply, responseBrief, replyBrief, factsSection } from './lib/peer.mjs';
import { researchBrief, parseResearch } from './lib/research.mjs';
import { checkFact, briefFact } from './lib/source-check.mjs';

const MEETINGS = join(STATE, 'meetings');
// The meeting pane is an MCP App view of start_meeting (Antigravity's mcp-app-development skill): a finished call to a
// tool whose view has an aux_pane entrypoint opens the side pane by itself, also mid-turn (probe of 2026-12-11). The
// page is read from disk on every open and reads the meeting through the app-only tool pane_data.
const VIEW_URI = `ui://${JSON.parse(readFileSync(new URL('./plugin.json', import.meta.url), 'utf8')).name}/meeting.html`;
const VIEW_FILE = new URL('./ui/meeting.html', import.meta.url);
const MCP_APP = 'text/html;profile=mcp-app';
const currentFile = join(STATE, 'current.json');
const currentId = () => (existsSync(currentFile) ? JSON.parse(readFileSync(currentFile, 'utf8')).id : null);
const dirOf = id => join(MEETINGS, id);
const read = (f, id = currentId()) => readFileSync(join(dirOf(id), f), 'utf8');
const readJson = (f, id) => JSON.parse(read(f, id));

/** The meeting in progress (its state), or null before the first meeting. */
function load() {
  const id = currentId();
  return id ? readJson('meeting.json', id) : null;
}
const save = s => writeFileSync(join(dirOf(s.id), 'meeting.json'), JSON.stringify(s, null, 1));
const event = (s, obj) => (s ? appendFileSync(join(dirOf(s.id), 'events.jsonl'), JSON.stringify({ at: new Date().toISOString(), ...obj }) + '\n') : log('events.jsonl', obj));
/** The seat token for a stage; a meeting opened before that stage existed gets one when first needed. */
function tokenFor(s, stage, member) {
  const found = Object.keys(s.tokens).find(t => s.tokens[t].stage === stage && s.tokens[t].member === member);
  if (found) return found;
  const token = randomBytes(6).toString('hex');
  s.tokens[token] = { stage, member }; save(s);
  return token;
}
const key = (stage, member) => `${stage}:${member}`;
const NO_MEETING = { text: '还没有会议：协调者先用 start_meeting 开会。', isError: true };
const STAGE_NAMES = { research: '调研', blind: '盲答', review: '审查', response: '回应', reply: '答复' };
// Research has a time limit: a member that has not submitted by then goes on with the shared facts only. Neon took
// 3.5–7 minutes, Hydrogen (the pro seat) 8–11 (2026-12-12); the user chose 15 minutes.
const RESEARCH_MINUTES = Number(process.env.ROUNDTABLE_RESEARCH_MINUTES ?? 15);
const reviewerOf = m => Object.keys(REVIEWS).find(r => REVIEWS[r] === m);
/** The first stage after `stage` that somebody has to act in, or null when the meeting can be finalized. */
const stageAfter = (s, stage) => STAGES.slice(STAGES.indexOf(stage) + 1).find(st => participants(s.accepted, st).length) ?? null;

function brief(s, stage, member) {
  const token = tokenFor(s, stage, member);
  const tail = `\n\n提交方式：完成后调用 submit 工具，token 填「${token}」，text 填你的完整作答原文。如果被退回，按退回原因修改后重新提交，直到被收下。`;
  let body;
  if (stage === 'research') {
    const sharedFacts = read(member + '.prompt.txt', s.id).split('\n').filter(l => /^F-\d+ /.test(l)).join('\n');
    body = `你是议员「${member}」。` + researchBrief({ system: read(member + '.system.txt', s.id), card: readJson('card.json', s.id), sharedFacts }) + tail;
  } else if (stage === 'blind') {
    body = `你是议员「${member}」。角色设定：${read(member + '.system.txt', s.id).trim()}\n\n${read(member + '.prompt.txt', s.id)}${tail}`;
  } else if (stage === 'review') {
    const author = REVIEWS[member];
    // The reviewer sees the author's facts and how each one was checked (12-05 roundtable, 3:0).
    body = `你是议员「${member}」，现在审查议员「${author}」的盲答。独立判断，只看下面这份答案和作者的事实底稿。\n\n被审查的答案：\n${s.accepted[key('blind', author)]}\n\n`
      + `作者的事实底稿（作者引用的编号以这里为准）：\n${factsSection(read(author + '.prompt.txt', s.id))}\n\n`
      + `作答格式：\n【审查 结果题】结论：没问题／有问题\n说明：引用答案里的事实编号说明理由。${tail}`;
  } else if (stage === 'response') {
    // Java responsePrompt: only an author whose review found a problem gets here.
    body = `你是议员「${member}」。` + responseBrief({ blind: s.accepted[key('blind', member)], review: s.accepted[key('review', reviewerOf(member))],
      facts: factsSection(read(member + '.prompt.txt', s.id)) }) + tail;
  } else {
    // Java replyPrompt: the reviewer of an author who insisted or partly conceded answers once.
    const author = REVIEWS[member];
    body = `你是议员「${member}」，你审查过议员「${author}」的盲答。` + replyBrief({ blind: s.accepted[key('blind', author)], review: s.accepted[key('review', member)],
      response: s.accepted[key('response', author)], facts: factsSection(read(author + '.prompt.txt', s.id)) }) + tail;
  }
  const sig = sign(body);
  writeFileSync(join(dirOf(s.id), `brief-${sig}.txt`), body); // measurement: lets the hook show what changed
  return `${body}\n${SIG_PREFIX}${sig}`;
}

function launchLine(s, stage, member) {
  const token = tokenFor(s, stage, member);
  const body = `你是议员「${member}」（席位 ${SEAT_AGENTS[member]}）。先调用 get_brief 工具（token 填「${token}」）取回你的完整简报，然后严格照简报去做。`;
  return `${body}\n${SIG_PREFIX}${sign(body)}`;
}

function getBrief({ token, part }) {
  const s = load(); if (!s) return NO_MEETING;
  const seat = s.tokens[token];
  if (!seat) return { text: '无效的席位令牌。', isError: true };
  if (seat.stage !== s.stage) return { text: `现在是「${s.stage}」阶段，这个令牌属于「${seat.stage}」阶段。`, isError: true };
  if (!participants(s.accepted, seat.stage).includes(seat.member)) return { text: `这一阶段不需要议员「${seat.member}」作答。`, isError: true };
  const parts = pages(brief(s, seat.stage, seat.member).split('\n' + SIG_PREFIX)[0]);
  const k = Math.min(Math.max(1, Number(part) || 1), parts.length);
  event(s, { type: 'get_brief', ...seat, part: k, of: parts.length });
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

const lines = (f, id) => read(f, id).split('\n').map(l => l.trim()).filter(Boolean);

/** null when the work is accepted, else the reason it goes back to the member. */
function validate(s, stage, member, text) {
  if (stage === 'research') return parseResearch(text).error;
  if (stage === 'blind') return parseBlind(text, readJson('outcome.json', s.id), new Set(lines(member + '.visible.txt', s.id)), member).error;
  if (stage === 'review') return /【审查 结果题】\s*结论：\s*(没问题|有问题)/.test(text) && /说明：/.test(text) ? null : '缺少【审查 结果题】结论：没问题／有问题，或缺少“说明：”';
  if (stage === 'response') return parseResponse(text).error;
  return parseReply(text).error;
}

function nextStep() {
  const s = load();
  if (!s) return { action: 'start_meeting', note: '还没有会议。先和用户确认要研判的股票、展望期和议题原话，把展望期换算成交易日数，再为这个议题拟三位分析视角明显不同的议员，调用 start_meeting。' };
  if (s.done) return { action: 'done', report: join(dirOf(s.id), 'report.md'), note: '这场会议已出报告；要开新会就调用 start_meeting。' };
  if (s.stage === 'research') {
    if (!s.researchStartedAt) { s.researchStartedAt = new Date().toISOString(); save(s); }
    else if (Date.now() - Date.parse(s.researchStartedAt) >= RESEARCH_MINUTES * 60000) closeResearch(s);
  }
  const stage = s.stage;
  if (!stage) return { action: 'finalize' };
  const pending = participants(s.accepted, stage).filter(m => !s.accepted[key(stage, m)]);
  const note = stage === 'research'
    ? `为下面每一位议员用 invoke_subagent 启动一个子智能体：TypeName 填 agent，Prompt 填 launch 原文，一字不改。可以同时启动。调研最多 ${RESEARCH_MINUTES} 分钟：都结束后调用 next_step；过了 ${RESEARCH_MINUTES} 分钟还有议员没结束，不用再等，直接调用 next_step，程序会截止调研，没交的议员只带共享材料继续。`
    : '为下面每一位议员用 invoke_subagent 启动一个子智能体：TypeName 填 agent，Prompt 填 launch 原文，一字不改。可以同时启动；全部结束后再调用 next_step。';
  return { action: 'launch_members', stage, note, launches: pending.map(m => ({ member: m, agent: SEAT_AGENTS[m], launch: launchLine(s, stage, m) })) };
}

/**
 * Ends research: a member with no submission goes on with the shared facts only; every checked fact gets its id
 * (F after the market facts, L from 1, in seat order) and each member's blind brief and visible ids are rewritten with
 * the shared facts plus only its own.
 */
function closeResearch(s) {
  const card = readJson('card.json', s.id), outcome = readJson('outcome.json', s.id), market = readJson('facts.json', s.id);
  s.research ??= {};
  let f = market.length + 1, l = 1;
  for (const m of MEMBERS) {
    s.research[m] ??= { facts: [], timedOut: true };
    for (const fact of s.research[m].facts) fact.id = fact.check.status === 'found' ? `F-${f++}` : `L-${l++}`;
  }
  MEMBERS.forEach((m, i) => {
    const own = s.research[m].facts.map(fact => briefFact(fact, fact.check, fact.id));
    const { prompt } = blindBrief({ card, outcome, facts: [...market, ...own], member: card.roles[i] });
    writeFileSync(join(dirOf(s.id), `${m}.prompt.txt`), prompt);
    writeFileSync(join(dirOf(s.id), `${m}.visible.txt`), [...market, ...own].map(x => x.id).join('\n') + '\n');
  });
  s.stage = stageAfter(s, 'research');
  save(s);
  event(s, { type: 'research_closed', timedOut: MEMBERS.filter(m => s.research[m].timedOut),
    facts: Object.fromEntries(MEMBERS.map(m => [m, s.research[m].facts.map(x => x.id)])) });
}

async function submit({ token, text }) {
  let s = load(); if (!s) return NO_MEETING;
  const seat = s.tokens[token];
  if (!seat) { event(s, { type: 'bad_token' }); return { text: '无效的席位令牌。', isError: true }; }
  if (seat.stage !== s.stage) { event(s, { type: 'out_of_order', seat }); return { text: `现在是「${s.stage}」阶段，不收「${seat.stage}」阶段的提交。`, isError: true }; }
  const k = key(seat.stage, seat.member);
  if (s.accepted[k]) return { text: '这份已经收下了。' };
  if (!participants(s.accepted, seat.stage).includes(seat.member)) { event(s, { type: 'not_needed', seat }); return { text: `这一阶段不需要议员「${seat.member}」作答。`, isError: true }; }
  const error = validate(s, seat.stage, seat.member, String(text || ''));
  let checked = null;
  if (!error && seat.stage === 'research') {
    // The program opens every cited page itself; the state is read again afterwards, since other members may have
    // submitted while the pages were being fetched.
    const asOf = readJson('card.json', s.id).asOf;
    const facts = parseResearch(text).facts;
    checked = await Promise.all(facts.map(async fact => ({ ...fact, check: await checkFact(fact, { asOf }) })));
    s = load();
    if (s.stage !== 'research') { event(s, { type: 'late_research', seat }); return { text: '调研已经截止，这份没有收下；接下来按简报只用共享材料作答。', isError: true }; }
    if (s.accepted[k]) return { text: '这份已经收下了。' };
  }
  s.attempts[k] = (s.attempts[k] || 0) + 1;
  event(s, { type: 'submit', ...seat, attempt: s.attempts[k], accepted: !error, error: error ? error.slice(0, 200) : undefined,
    ...(checked ? { checks: checked.map(x => x.check.status) } : {}) });
  if (error) { save(s); return { text: `不合格，已退回：${error}。请修改后重新提交。`, isError: true }; }
  s.accepted[k] = text;
  if (checked) (s.research ??= {})[seat.member] = { facts: checked, timedOut: false };
  if (participants(s.accepted, s.stage).every(m => s.accepted[key(s.stage, m)])) {
    if (s.stage === 'research') { closeResearch(s); return { text: `已收下议员「${seat.member}」的调研。` }; }
    s.stage = stageAfter(s, s.stage);
  }
  save(s); return { text: `已收下议员「${seat.member}」的${STAGE_NAMES[seat.stage]}。` };
}

const refuse = text => ({ text: `${text}没有开会。`, isError: true });
const shanghaiNow = () => new Date(Date.now() + 8 * 3600 * 1000).toISOString(); // China has no daylight saving time
const pct = x => (x * 100).toFixed(1);

/** The request's problem in words, or null; nothing is fetched or opened for a bad request. */
function badRequest({ code, horizon_days: horizon, topic, roles }, stock) {
  if (!stock) return `认不出股票代码「${code ?? ''}」：A 股填 6 位代码，港股填 5 位以内的代码或「代码.HK」。`;
  if (stock.market === 'bj') return '暂不支持北交所股票：腾讯日K接口不提供它的历史数据。';
  if (!Number.isInteger(horizon) || horizon < 1) return 'horizon_days 必须是正整数：展望期换算成的交易日数。';
  if (typeof topic !== 'string' || javaBlank(topic)) return '议题说明不能为空：填用户的原话。';
  if (!Array.isArray(roles) || roles.length !== MEMBERS.length) return `roles 需要恰好三位议员，每位 {name, persona}。`;
  if (roles.some(r => typeof r?.name !== 'string' || javaBlank(r.name))) return '每位议员都要有名字（name）。';
  if (roles.some(r => /[\n「」]/.test(r.name))) return '议员名字（name）里不能有换行或「」。';
  if (new Set(roles.map(r => r.name.trim())).size !== roles.length) return '三位议员的名字不能重复。';
  if (roles.some(r => typeof r.persona !== 'string' || javaBlank(r.persona))) return '每位议员都要写分析视角（persona）。';
  return null;
}

/** start_meeting called with {} (the side pane's "+" menu does that): show the current meeting, open nothing. */
function showPane() {
  const s = load();
  return { text: s ? `会议面板显示当前会议 ${s.id}。` : '还没有会议：协调者用 start_meeting 开会后，会议面板会显示它。' };
}

let starting = false;
async function startMeeting(args) {
  if (Object.keys(args).length === 0) return showPane();
  if (starting) return { text: '上一个开会请求还在取数据，等它结束再试。', isError: true };
  const stock = normalizeStock(args.code);
  const problem = badRequest(args, stock);
  if (problem) return refuse(problem);
  const old = load();
  const busy = old && !old.done && !old.abandonedAt;
  if (busy && args.abandon_current !== true) {
    return refuse(`上一场会议（${old.id}：${readJson('card.json', old.id).topic}）还没结束。要放弃它另开新会，须用户明确同意后再调用一次，并把 abandon_current 填 true；它的记录会保留。`);
  }
  starting = true;
  try {
    const horizon = args.horizon_days;
    let got;
    try { got = await fetchDailyBars(stock, { limit: 1300 }); } catch (e) { return refuse(`取日K失败（腾讯证券）：${e.message}。`); }
    const bars = settledBars(got.bars, stock.market);
    const currency = stock.market === 'hk' ? '港元' : '元';
    const priced = buildPriceOutcome({ bars, horizon, source: got.source, adjusted: got.adjusted, currency });
    if (priced.gap) return refuse(`历史不够：展望 ${horizon} 个交易日的结果题至少要 ${horizon + VOLATILITY_WINDOW + 1} 根日K，${got.source}只给了 ${bars.length} 根。`);

    const outcome = priced.question;
    const facts = [...priced.barFacts, priced.referenceFact].map((f, i) => ({ id: `F-${i + 1}`, ...f }));
    const now = shanghaiNow();
    const card = { topic: args.topic, horizon: `未来${horizon}个交易日（自${outcome.baseDate}收盘起）`, asOf: now.slice(0, 10),
      horizonDays: horizon, stock, source: got.source, adjusted: got.adjusted, currency, roles: args.roles };
    const base = `${now.slice(0, 10).replaceAll('-', '')}-${now.slice(11, 19).replaceAll(':', '')}-${stock.market}${stock.symbol}`;
    let id = base;
    for (let n = 2; existsSync(dirOf(id)); n++) id = `${base}-${n}`;
    mkdirSync(dirOf(id), { recursive: true });
    const write = (f, text) => writeFileSync(join(dirOf(id), f), text);
    write('card.json', JSON.stringify(card, null, 1));
    write('outcome.json', JSON.stringify(outcome));
    write('facts.json', JSON.stringify(facts, null, 1));
    MEMBERS.forEach((m, i) => {
      const { system, prompt } = blindBrief({ card, outcome, facts, member: args.roles[i] });
      write(`${m}.system.txt`, system);
      write(`${m}.prompt.txt`, prompt);
      write(`${m}.visible.txt`, facts.map(f => f.id).join('\n') + '\n');
    });
    const s = { id, stage: STAGES[0], tokens: {}, accepted: {}, attempts: {}, done: false, createdAt: new Date().toISOString() };
    for (const stage of STAGES) for (const m of MEMBERS) s.tokens[randomBytes(6).toString('hex')] = { stage, member: m };
    save(s);
    if (busy) { old.abandonedAt = new Date().toISOString(); save(old); event(old, { type: 'abandoned', for: id }); }
    writeFileSync(currentFile, JSON.stringify({ id }));
    event(s, { type: 'started', code: stock.market + stock.symbol, horizon, bars: bars.length, source: got.source });
    return { text: [`已开会：${id}${busy ? `（上一场 ${old.id} 已放弃，记录保留）` : ''}`, `议题：${card.topic}`,
      `展望期：${card.horizon}；截至：${card.asOf}`, `结果题：${outcome.title}`,
      ...outcome.options.map(o => `  ${o.id} ${o.label}（历史上占 ${pct(outcome.historyBins[o.id])}%）`),
      `材料：程序按${got.source}日K算出 ${facts.length} 条行情事实（含历史参照），三位议员看同一份材料。`,
      `议员：${MEMBERS.map((m, i) => `${m}「${args.roles[i].name}」（${SEAT_TIERS[SEAT_AGENTS[m]]}）`).join('，')}`,
      '把展望期换算和这些档位告诉用户；会议面板已在右侧打开，会实时显示会议进展。',
      '然后调用 next_step。'].join('\n') };
  } finally { starting = false; }
}

function finalize() {
  const s = load(); if (!s) return NO_MEETING;
  if (s.stage) { event(s, { type: 'finalize_too_early', stage: s.stage }); return { text: `还不能出报告：「${s.stage}」阶段没完成。`, isError: true }; }
  const card = readJson('card.json', s.id), outcome = readJson('outcome.json', s.id);
  // Accepted answers parsed again with the same parser that accepted them: probabilities per option, as fractions.
  const probs = MEMBERS.map(m => parseBlind(s.accepted[key('blind', m)], outcome, new Set(lines(m + '.visible.txt', s.id)), m).answers[0].probabilities);
  const pooled = Object.fromEntries(outcome.options.map(o => [o.id, probs.reduce((a, p) => a + p[o.id], 0) / probs.length]));
  const roleOf = m => card.roles[MEMBERS.indexOf(m)].name;
  // Each author's class after review (Java CruxPeerDiscussion.project); a final disagreement names its kind.
  const classOf = m => {
    const c = classify(s.accepted, m), reply = s.accepted[key('reply', reviewerOf(m))];
    return c === '最终分歧' && reply ? `${c}（${parseReply(reply).disputeType}）` : c;
  };
  const section = m => {
    const r = reviewerOf(m), response = s.accepted[key('response', m)], reply = s.accepted[key('reply', r)];
    const research = s.research?.[m];
    const LABEL = { found: '原文核实', mismatch: '原文未找到', unmatched: '原文未找到', unfetched: '未能核对', late: '低置信' };
    const researchLines = !research ? ['（这场会没有调研阶段）'] : research.timedOut ? ['调研超时，没有私有事实，只用共享的行情材料。']
      : !research.facts.length ? ['没有找到可用的事实。']
      : research.facts.map(f => `- ${f.id} [${LABEL[f.check.status]}] ${f.statement}（${f.check.finalUrl || f.url}，${f.date}${f.check.reason ? `；${f.check.reason}` : ''}）`);
    return [`## 议员「${m}」${roleOf(m)}`, '### 调研（只有这位议员看得到）', ...researchLines, '### 盲答', s.accepted[key('blind', m)], `### 议员「${r}」的审查`, s.accepted[key('review', r)],
      '### 回应', response ?? '审查结论是没问题，不需要回应。',
      ...(reply ? [`### 议员「${r}」的答复`, reply] : []), `### 审查归类\n${classOf(m)}`].join('\n');
  };
  const report = ['# 圆桌会议报告', '', `- 议题：${card.topic}`, `- 展望期：${card.horizon}；截至：${card.asOf}`, `- 结果题：${outcome.title}`,
    `- 议员：${MEMBERS.map(m => `${m}「${roleOf(m)}」`).join('，')}`, '',
    '## 合并分布（三位议员盲答的简单平均）',
    ...outcome.options.map(o => `- ${o.id} ${o.label}：盲答平均 ${pct(pooled[o.id])}%${outcome.historyBins ? `，历史参照 ${pct(outcome.historyBins[o.id])}%` : ''}`),
    '', '审查和回应之后的修订没有计入这个平均。', '',
    '## 审查结果（每位议员的结果题经审查后的归类）', ...MEMBERS.map(m => `- ${m}：${classOf(m)}`), '',
    ...MEMBERS.map(section)].join('\n');
  writeFileSync(join(dirOf(s.id), 'report.md'), report); s.done = true; save(s);
  event(s, { type: 'finalized', pooled: outcome.options.map(o => Number(pct(pooled[o.id]))) });
  return { text: `报告已生成：${join(dirOf(s.id), 'report.md')}` };
}

const tools = [
  { name: 'start_meeting', description: 'Coordinator only. Open a meeting on how a stock\'s price will move; the program fetches the daily bars and builds the outcome question, the market facts and the members\' briefs. First settle with the user the stock, the outlook and their question. code: an A-share six-digit code or a Hong Kong code (09988 or 9988.HK). horizon_days: the outlook converted into trading days of that market; tell the user the number you used. topic: the user\'s own words. roles: exactly three members, each {name, persona}: make up three clearly different analytic perspectives that suit this topic. abandon_current: true only after the user agreed to abandon an unfinished meeting (its records are kept). Opening a meeting needs code, horizon_days, topic and roles; called with no arguments it only shows the meeting pane.',
    // No required arguments: the side pane's "+" menu launches the view by calling this tool with {}.
    inputSchema: { type: 'object', properties: { code: { type: 'string' }, horizon_days: { type: 'integer', minimum: 1 }, topic: { type: 'string' },
      roles: { type: 'array', minItems: 3, maxItems: 3, items: { type: 'object', properties: { name: { type: 'string' }, persona: { type: 'string' } }, required: ['name', 'persona'] } },
      abandon_current: { type: 'boolean' } } },
    _meta: { ui: { resourceUri: VIEW_URI }, 'com.google.antigravity/ui': { entrypoints: [{ type: 'aux_pane', title: '圆桌' }] } } },
  { name: 'pane_data', description: 'For the meeting pane only: the current meeting as the pane shows it.', inputSchema: { type: 'object', properties: {} },
    _meta: { ui: { visibility: ['app'] } } },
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
  if (m.method === 'initialize') return send({ jsonrpc: '2.0', id: m.id, result: { protocolVersion: m.params?.protocolVersion || '2025-06-18', capabilities: { tools: {}, resources: {} }, serverInfo: { name: 'roundtable', version: '0.1.0' } } });
  if (m.method === 'tools/list') return send({ jsonrpc: '2.0', id: m.id, result: { tools } });
  if (m.method === 'resources/list') return send({ jsonrpc: '2.0', id: m.id, result: { resources: [{ uri: VIEW_URI, name: '圆桌会议面板', mimeType: MCP_APP }] } });
  if (m.method === 'resources/templates/list') return send({ jsonrpc: '2.0', id: m.id, result: { resourceTemplates: [] } });
  if (m.method === 'resources/read') {
    if (m.params?.uri !== VIEW_URI) return send({ jsonrpc: '2.0', id: m.id, error: { code: -32002, message: 'resource not found' } });
    return send({ jsonrpc: '2.0', id: m.id, result: { contents: [{ uri: VIEW_URI, mimeType: MCP_APP, text: readFileSync(VIEW_FILE, 'utf8'), _meta: { ui: { prefersBorder: false } } }] } });
  }
  if (m.method === 'tools/call') {
    const a = m.params.arguments || {};
    const run = { next_step: () => ({ text: JSON.stringify(nextStep(), null, 1) }), get_brief: () => getBrief(a), submit: () => submit(a),
      finalize: () => finalize(), start_meeting: () => startMeeting(a),
      pane_data: () => ({ text: '会议面板数据', structured: buildPaneData({ stateDir: STATE }) }) }[m.params.name] || (() => ({ text: 'unknown tool', isError: true }));
    Promise.resolve().then(run)
      .catch(e => { log('events.jsonl', { type: 'server_error', message: e.message }); return { text: 'server error: ' + e.message, isError: true }; })
      .then(r => send({ jsonrpc: '2.0', id: m.id, result: { content: [{ type: 'text', text: r.text }], ...(r.structured ? { structuredContent: r.structured } : {}), isError: !!r.isError } }));
    return;
  }
  if (m.method === 'ping') return send({ jsonrpc: '2.0', id: m.id, result: {} });
  send({ jsonrpc: '2.0', id: m.id, error: { code: -32601, message: 'method not found' } });
});
