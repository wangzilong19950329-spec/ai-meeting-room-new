// A whole meeting through the MCP server with members simulated by the test: the coordinator opens it on a stock
// code and horizon with three roles it made up, the program fetches the daily bars (a fake Tencent here), builds the
// outcome question, the market facts and each member's brief, and the meeting runs blind answers, reviews and
// responses to a report pooled on this meeting's own intervals. The server runs from a copy of the plugin without
// its data/ folder, so nothing from an earlier meeting is used. One meeting at a time; abandoning keeps its records.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, cpSync, readFileSync, existsSync, readdirSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createInterface } from 'node:readline';
import './support/fake-tencent.mjs';
import { normalizeStock, fetchDailyBars } from '../lib/market-data.mjs';
import { buildPriceOutcome } from '../lib/stock-facts.mjs';
import { blindBrief } from '../lib/brief.mjs';

const ROOT = new URL('..', import.meta.url).pathname;
const PLUGIN = mkdtempSync(join(tmpdir(), 'rt-plugin-'));
cpSync(ROOT, PLUGIN, { recursive: true, filter: src => !/\/(data|test|sidecars)(\/|$)/.test(src.slice(ROOT.length - 1)) });

const ROLES = [
  { name: '白酒行业研究员', persona: '跟踪高端白酒的批价、渠道库存和提价节奏。' },
  { name: '量化交易员', persona: '看成交、波动和资金流向。' },
  { name: '基准率分析师', persona: '先从历史参照出发，再看个案差异。' },
];
const TOPIC = '贵州茅台未来一个月走势';
const today = new Date(Date.now() + 8 * 3600 * 1000).toISOString().slice(0, 10);

function startServer(env = {}) {
  const state = env.PLUGIN_DATA || mkdtempSync(join(tmpdir(), 'rt-state-'));
  const child = spawn(process.execPath, ['--import', join(ROOT, 'test/support/fake-tencent.mjs'), join(PLUGIN, 'server.mjs')], {
    env: { HOME: process.env.HOME, PATH: dirname(process.execPath), ...env, PLUGIN_DATA: state },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  const waiting = new Map(); let next = 1;
  createInterface({ input: child.stdout }).on('line', line => {
    const msg = JSON.parse(line); waiting.get(msg.id)?.(msg); waiting.delete(msg.id);
  });
  const rpc = (method, params = {}) => new Promise(resolve => {
    const id = next++; waiting.set(id, resolve); child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
  });
  const call = async (name, args = {}) => {
    const r = (await rpc('tools/call', { name, arguments: args })).result;
    return { text: r.content[0].text, isError: r.isError };
  };
  const step = async () => JSON.parse((await call('next_step')).text);
  return { state, rpc, call, step, stop: () => child.kill() };
}
const open = (server, args = {}) => server.call('start_meeting', { code: '600519', horizon_days: 20, topic: TOPIC, roles: ROLES, ...args });
const current = state => JSON.parse(readFileSync(join(state, 'current.json'), 'utf8')).id;
const meetingDir = (state, id = current(state)) => join(state, 'meetings', id);
const readJson = path => JSON.parse(readFileSync(path, 'utf8'));
const tokenOf = launch => launch.match(/token 填「([0-9a-f]+)」/)[1];

const PROBS = { 甲: [10, 20, 40, 20, 10], 乙: [5, 25, 40, 22, 8], 丙: [15, 25, 30, 20, 10] };
function blindAnswer(outcome, p) {
  const driver = n => `【驱动 ${n}】主张${n}\n依据：F-1 与 F-10\n我的预测：未来二十个交易日内收盘价在某区间（假设）\n什么情况说明我错了：跌破某价位\n对结果题的影响：抬高 C 档\n重要性：3`;
  return `【结果题】${outcome.options.map((o, i) => `${o.label}：${p[i]}%`).join('　')}\n理由：F-1 与 F-10 说明区间判断\n${[1, 2, 3].map(driver).join('\n')}`;
}

test('no meeting yet: next_step asks for start_meeting; the tools are the meeting tools', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    const names = (await server.rpc('tools/list')).result.tools.map(t => t.name).sort();
    assert.deepEqual(names, ['finalize', 'get_brief', 'next_step', 'pane_data', 'start_meeting', 'submit']);
    assert.equal((await server.step()).action, 'start_meeting');
  } finally { server.stop(); }
});

test('a request that cannot be served opens no meeting and says why', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    const refusals = [
      [{ code: 'AAPL' }, /代码/],
      [{ code: '830799' }, /北交所|不支持/],
      [{ horizon_days: 0 }, /交易日/],
      [{ horizon_days: 2.5 }, /交易日/],
      [{ horizon_days: undefined }, /交易日/],
      [{ topic: '  ' }, /议题/],
      [{ roles: ROLES.slice(0, 2) }, /三位/],
      [{ roles: [ROLES[0], ROLES[1], { ...ROLES[2], name: ROLES[0].name }] }, /名字/],
      [{ roles: [ROLES[0], ROLES[1], { name: '空视角', persona: ' ' }] }, /视角/],
    ];
    for (const [args, reason] of refusals) {
      const r = await open(server, args);
      assert.equal(r.isError, true, JSON.stringify(args));
      assert.match(r.text, reason, JSON.stringify(args));
    }
    assert.equal(existsSync(join(server.state, 'current.json')), false);
    assert.equal((await server.step()).action, 'start_meeting');
  } finally { server.stop(); }
});

test('a failed fetch or a short history opens no meeting', async () => {
  for (const [env, reason] of [[{ FAKE_TENCENT_MODE: 'http503' }, /503/], [{ FAKE_TENCENT_BARS: '200' }, /历史不够/]]) {
    const server = startServer(env);
    try {
      await server.rpc('initialize', { protocolVersion: '2025-06-18' });
      const r = await open(server);
      assert.equal(r.isError, true);
      assert.match(r.text, reason);
      assert.equal(existsSync(join(server.state, 'current.json')), false);
    } finally { server.stop(); }
  }
});

test('a whole meeting on simulated members, from opening to a report on its own intervals', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    const opened = await open(server);
    assert.equal(opened.isError, false, opened.text);
    const dir = meetingDir(server.state);

    // What the program computes from the window the fetcher takes of the fake's bars (this process's fetch is the
    // same fake, preloaded by the import above; the window itself is pinned in market-data.test.mjs).
    const got = await fetchDailyBars(normalizeStock('600519'), { limit: 1300 });
    assert.equal(got.bars.length, 1310);
    const priced = buildPriceOutcome({ bars: got.bars, horizon: 20, source: '腾讯证券', adjusted: true, currency: '元' });
    const outcome = readJson(join(dir, 'outcome.json'));
    assert.deepStrictEqual(outcome, JSON.parse(JSON.stringify(priced.question)));
    const facts = readJson(join(dir, 'facts.json'));
    assert.deepStrictEqual(facts, [...priced.barFacts, priced.referenceFact].map((f, i) => ({ id: `F-${i + 1}`, ...f })));
    assert.equal(facts.length, 10);
    const card = readJson(join(dir, 'card.json'));
    assert.deepEqual({ topic: card.topic, horizon: card.horizon, asOf: card.asOf },
      { topic: TOPIC, horizon: `未来20个交易日（自${outcome.baseDate}收盘起）`, asOf: today });
    for (const o of outcome.options) assert.ok(opened.text.includes(o.label), 'the opening reply shows the intervals');
    // The pane opens by itself from start_meeting's own view (meeting-pane.test.mjs); the coordinator no longer has a
    // link to pass on, which it dropped in a real meeting on 2026-12-11.
    assert.doesNotMatch(opened.text, /sidecar:\/\//);

    // Research first (3b, research.test.mjs covers it): nobody finds anything here, so the blind briefs keep only the
    // shared market facts.
    let s = await server.step();
    assert.equal(s.stage, 'research');
    for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: '没有找到可用的事实。' })).isError, false);
    // Blind answers: each member's brief is the Java-format brief built from this meeting's card and facts.
    s = await server.step();
    assert.equal(s.action, 'launch_members');
    assert.equal(s.stage, 'blind');
    for (const [i, l] of s.launches.entries()) {
      const brief = (await server.call('get_brief', { token: tokenOf(l.launch) })).text;
      const { system, prompt } = blindBrief({ card, outcome, facts, member: ROLES[i] });
      assert.ok(brief.startsWith(`你是议员「${l.member}」。角色设定：${system}\n\n${prompt}`), `brief of ${l.member}`);
      if (i === 0) { // the bundled parser sends a malformed answer back with its reasons
        const bad = await server.call('submit', { token: tokenOf(l.launch), text: '我觉得会涨。' });
        assert.equal(bad.isError, true);
        assert.match(bad.text, /结果题必须恰好出现一次，当前 0 次；驱动必须为 3–5 个/);
        assert.match(bad.text, /以下文字程序没有读到/);
      }
      const r = await server.call('submit', { token: tokenOf(l.launch), text: blindAnswer(outcome, PROBS[l.member]) });
      assert.equal(r.isError, false, r.text);
    }
    // Reviews and responses.
    s = await server.step();
    assert.equal(s.stage, 'review');
    for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: '【审查 结果题】结论：有问题\n说明：F-1 不支持这么高的 C 档。' })).isError, false);
    s = await server.step();
    assert.equal(s.stage, 'response');
    for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: '【回应 1】部分承认\n理由：F-2 确实偏弱。\n保留：C 档不变' })).isError, false);
    // A partial concession goes back to the reviewer once (Java rules; peer-meeting.test.mjs covers every case).
    s = await server.step();
    assert.equal(s.stage, 'reply');
    for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: '【答复 1】撤回\n理由：F-2 说明了保留部分。' })).isError, false);

    assert.equal((await server.step()).action, 'finalize');
    assert.equal((await server.call('finalize')).isError, false);
    const report = readFileSync(join(dir, 'report.md'), 'utf8');
    outcome.options.forEach((o, i) => {
      const pooled = ((PROBS.甲[i] + PROBS.乙[i] + PROBS.丙[i]) / 3).toFixed(1);
      const history = (outcome.historyBins[o.id] * 100).toFixed(1);
      assert.ok(report.includes(`- ${o.id} ${o.label}：盲答平均 ${pooled}%，历史参照 ${history}%`), `report line for ${o.id}`);
    });
    assert.ok(report.includes(TOPIC));
    assert.equal((await server.step()).action, 'done');
  } finally { server.stop(); }
});

test('one meeting at a time: a new one needs the old one abandoned, and the old records stay', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    assert.equal((await open(server)).isError, false);
    const first = current(server.state);
    const oldToken = tokenOf((await server.step()).launches[0].launch);

    const refused = await open(server, { code: '09988', topic: '阿里巴巴未来一个月' });
    assert.equal(refused.isError, true);
    assert.match(refused.text, /abandon_current/);
    assert.equal(current(server.state), first);

    // A bad request with abandon_current does not abandon anything.
    assert.equal((await open(server, { code: 'AAPL', abandon_current: true })).isError, true);
    assert.equal(readJson(join(meetingDir(server.state, first), 'meeting.json')).abandonedAt, undefined);

    const second = await open(server, { code: '09988', topic: '阿里巴巴未来一个月', abandon_current: true });
    assert.equal(second.isError, false, second.text);
    assert.notEqual(current(server.state), first);
    assert.ok(readJson(join(meetingDir(server.state, first), 'meeting.json')).abandonedAt, 'the old meeting is marked abandoned');
    assert.ok(existsSync(join(meetingDir(server.state, first), 'outcome.json')), 'the old records are kept');
    assert.equal(readdirSync(join(server.state, 'meetings')).length, 2);
    assert.equal(readJson(join(meetingDir(server.state), 'card.json')).currency, '港元');
    assert.equal((await server.call('get_brief', { token: oldToken })).isError, true, 'tokens of the abandoned meeting no longer work');
  } finally { server.stop(); }
});
