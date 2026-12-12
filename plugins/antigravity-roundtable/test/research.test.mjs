// 3b through the MCP server (approved 2026-12-11): a research stage before the blind answers, where each member submits
// up to 8 facts with URL, verbatim quote and date; the program checks each against its page (F if found and not after
// asOf, else L with the reason) and gives each member a blind brief with the shared market facts plus only its own
// facts; the reviewer sees the author's facts. Research closes when all have submitted or its time is up: a member
// without a submission goes on with the shared facts only, and a late submission is refused.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createInterface } from 'node:readline';
import { buildPaneData } from '../lib/pane-data.mjs';

const ROOT = new URL('..', import.meta.url).pathname;
const ROLES = [{ name: '行业研究员', persona: '看行业。' }, { name: '量化交易员', persona: '看量价。' }, { name: '政策分析师', persona: '看政策。' }];
const BODY = '<html><body>' + '<p>贵州茅台前三季度实现营业收入1309.71亿元，同比增长1.96%；第三季度飞天茅台批价企稳在1800元附近。</p>'.repeat(4) + '</body></html>';
const WEB = {
  'https://news.example.cn/a/1.html': { body: BODY },
  'https://report.example.cn/r.pdf': { type: 'application/pdf', body: '%PDF-1.7' },
};
const fact = (n, url, quote, date = '2026-12-01') => `【事实 ${n}】\n陈述：事实${n}\n网址：${url}\n原话：${quote}\n发布日期：${date}`;

function startServer(env = {}) {
  const state = mkdtempSync(join(tmpdir(), 'rt-research-'));
  const webFile = join(state, 'web.json');
  writeFileSync(webFile, JSON.stringify(WEB));
  const child = spawn(process.execPath, ['--import', join(ROOT, 'test/support/fake-tencent.mjs'), join(ROOT, 'server.mjs')], {
    env: { HOME: process.env.HOME, PATH: dirname(process.execPath), PLUGIN_DATA: state, FAKE_WEB: webFile, ...env }, stdio: ['pipe', 'pipe', 'pipe'],
  });
  const waiting = new Map(); let next = 1;
  createInterface({ input: child.stdout }).on('line', line => { const m = JSON.parse(line); waiting.get(m.id)?.(m); waiting.delete(m.id); });
  const rpc = (method, params = {}) => new Promise(resolve => { const id = next++; waiting.set(id, resolve); child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n'); });
  const call = async (name, args = {}) => { const r = (await rpc('tools/call', { name, arguments: args })).result; return { text: r.content[0].text, isError: r.isError }; };
  const step = async () => JSON.parse((await call('next_step')).text);
  return { state, rpc, call, step, stop: () => child.kill() };
}
const tokenOf = launch => launch.match(/token 填「([0-9a-f]+)」/)[1];
async function open(server) {
  await server.rpc('initialize', { protocolVersion: '2025-06-18' });
  const opened = await server.call('start_meeting', { code: '600519', horizon_days: 20, topic: '茅台一个月', roles: ROLES });
  assert.equal(opened.isError, false, opened.text);
  return JSON.parse(readFileSync(join(server.state, 'current.json'), 'utf8')).id;
}
const byMember = s => Object.fromEntries(s.launches.map(l => [l.member, l]));

test('research: own checked facts in the blind brief, the reviewer sees the author\'s, others see none', async () => {
  const server = startServer();
  try {
    const id = await open(server);
    let s = await server.step();
    assert.equal(s.stage, 'research', 'research comes before the blind answers');
    const L = byMember(s);
    const brief = (await server.call('get_brief', { token: tokenOf(L.甲.launch) })).text;
    for (const rule of ['最多 8 条', 'search_web', '逐字', '繁体就写繁体', '发布日期', 'F-10', '程序会打开网页核对原话']) assert.ok(brief.includes(rule), rule);
    // Antigravity agents have no read_url_content (2026-12-12: no seat ever read a page; Hydrogen, told to open pages,
    // searched 54 times until the time limit), so the brief must not ask for it.
    assert.ok(!brief.includes('read_url_content'));
    assert.match(s.note, /调研最多 15 分钟/, 'research time limit (user, 2026-12-12)');

    const bad = await server.call('submit', { token: tokenOf(L.甲.launch), text: '【事实 1】\n陈述：缺网址\n原话：贵州茅台前三季度实现营业收入1309.71亿元\n发布日期：2026-12-01' });
    assert.equal(bad.isError, true);
    assert.match(bad.text, /网址/);
    const nine = Array.from({ length: 9 }, (_, i) => fact(i + 1, 'https://news.example.cn/a/1.html', '贵州茅台前三季度实现营业收入1309.71亿元')).join('\n');
    assert.match((await server.call('submit', { token: tokenOf(L.甲.launch), text: nine })).text, /最多 8 条/);

    const 甲 = [fact(1, 'https://news.example.cn/a/1.html', '贵州茅台前三季度实现营业收入1309.71亿元，同比增长1.96%。'),
      fact(2, 'https://news.example.cn/a/1.html', '第三季度飞天茅台批价企稳在1900元附近')].join('\n');
    assert.equal((await server.call('submit', { token: tokenOf(L.甲.launch), text: 甲 })).isError, false);
    assert.equal((await server.call('submit', { token: tokenOf(L.乙.launch), text: fact(1, 'https://report.example.cn/r.pdf', '公司公告的完整原文在这份文件里') })).isError, false);
    assert.equal((await server.call('submit', { token: tokenOf(L.丙.launch), text: '没有找到可用的事实。' })).isError, false, 'a member may find nothing');

    s = await server.step();
    assert.equal(s.stage, 'blind');
    const B = byMember(s);
    const blind = async m => (await server.call('get_brief', { token: tokenOf(B[m].launch) })).text;
    const [a, b, c] = [await blind('甲'), await blind('乙'), await blind('丙')];
    assert.match(a, /F-11 \[原文核实\] 事实1/);
    assert.match(a, /L-1 \[原文未找到\] 事实2/);
    assert.match(a, /不一致/);
    assert.match(b, /L-2 \[未能核对\] 事实1/);
    assert.match(b, /PDF/);
    for (const other of [b, c]) assert.ok(!other.includes('F-11'), 'nobody else sees 甲\'s facts');
    assert.ok(!c.includes('L-1') && !c.includes('L-2'));
    assert.ok(a.includes('F-10 ') && c.includes('F-10 '), 'shared market facts for all');

    const outcome = JSON.parse(readFileSync(join(server.state, 'meetings', id, 'outcome.json'), 'utf8'));
    const answer = cite => `【结果题】${outcome.options.map((o, i) => `${o.label}：${[10, 20, 40, 20, 10][i]}%`).join('　')}\n理由：${cite} 与 F-10\n`
      + [1, 2, 3].map(n => `【驱动 ${n}】主张${n}\n依据：${cite}\n我的预测：某区间（假设）\n什么情况说明我错了：跌破某价位\n对结果题的影响：抬高 C 档\n重要性：3`).join('\n');
    assert.match((await server.call('submit', { token: tokenOf(B.乙.launch), text: answer('F-11') })).text, /F-11 不存在或对你不可见/);
    assert.equal((await server.call('submit', { token: tokenOf(B.甲.launch), text: answer('F-11') })).isError, false);
    assert.equal((await server.call('submit', { token: tokenOf(B.乙.launch), text: answer('L-2') })).isError, false);
    assert.equal((await server.call('submit', { token: tokenOf(B.丙.launch), text: answer('F-1') })).isError, false);

    s = await server.step();
    assert.equal(s.stage, 'review');
    const review = (await server.call('get_brief', { token: tokenOf(byMember(s).丙.launch) })).text; // 丙 reviews 甲
    assert.match(review, /F-11 \[原文核实\] 事实1/, 'the reviewer sees the author\'s facts and their check');

    const pane = buildPaneData({ stateDir: server.state });
    assert.deepEqual(pane.facts.find(f => f.id === 'F-11').seenBy, ['甲']);
    assert.deepEqual(pane.members.map(m => m.research?.facts.length ?? null), [2, 1, 0]);
  } finally { server.stop(); }
});

test('research closes at its time limit: the late member goes on with shared facts, a late submission is refused', async () => {
  const server = startServer({ ROUNDTABLE_RESEARCH_MINUTES: '0' });
  try {
    await open(server);
    let s = await server.step();
    assert.equal(s.stage, 'research');
    assert.match(s.note, /分钟/);
    const L = byMember(s);
    assert.equal((await server.call('submit', { token: tokenOf(L.甲.launch), text: fact(1, 'https://news.example.cn/a/1.html', '贵州茅台前三季度实现营业收入1309.71亿元') })).isError, false);
    s = await server.step();
    assert.equal(s.stage, 'blind', 'time is up: blind answers start without waiting for 乙 and 丙');
    const late = await server.call('submit', { token: tokenOf(L.乙.launch), text: fact(1, 'https://news.example.cn/a/1.html', '贵州茅台前三季度实现营业收入1309.71亿元') });
    assert.equal(late.isError, true);
    const pane = buildPaneData({ stateDir: server.state });
    assert.deepEqual(pane.members.map(m => m.research?.timedOut ?? false), [false, true, true]);
  } finally { server.stop(); }
});

test('seat agents are given only tools Antigravity has', async () => {
  const { readFileSync: read } = await import('node:fs');
  for (const seat of ['roundtable-seat-pro', 'roundtable-seat-inherit']) {
    const head = read(join(ROOT, 'agents', `${seat}.md`), 'utf8').split('---')[1];
    assert.match(head, /^tools: \[search_web\]$/m, seat);
    assert.ok(!read(join(ROOT, 'agents', `${seat}.md`), 'utf8').includes('read_url_content'), seat);
  }
});
