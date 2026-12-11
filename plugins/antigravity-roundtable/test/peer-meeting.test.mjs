// The review → response → reviewer-reply stages through the MCP server, by the Java rules: an author whose review found
// no problem is not asked to respond; an author who insists or partly concedes goes back to the reviewer once; stages
// nobody needs are skipped; the report and the pane show each author's class.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createInterface } from 'node:readline';
import { buildPaneData } from '../lib/pane-data.mjs';

const ROOT = new URL('..', import.meta.url).pathname;
const ROLES = [{ name: '行业研究员', persona: '看行业。' }, { name: '量化交易员', persona: '看量价。' }, { name: '基准率分析师', persona: '看历史。' }];

function startServer() {
  const state = mkdtempSync(join(tmpdir(), 'rt-peer-'));
  const child = spawn(process.execPath, ['--import', join(ROOT, 'test/support/fake-tencent.mjs'), join(ROOT, 'server.mjs')], {
    env: { HOME: process.env.HOME, PATH: dirname(process.execPath), PLUGIN_DATA: state }, stdio: ['pipe', 'pipe', 'pipe'],
  });
  const waiting = new Map(); let next = 1;
  createInterface({ input: child.stdout }).on('line', line => { const m = JSON.parse(line); waiting.get(m.id)?.(m); waiting.delete(m.id); });
  const rpc = (method, params = {}) => new Promise(resolve => { const id = next++; waiting.set(id, resolve); child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n'); });
  const call = async (name, args = {}) => { const r = (await rpc('tools/call', { name, arguments: args })).result; return { text: r.content[0].text, isError: r.isError }; };
  const step = async () => JSON.parse((await call('next_step')).text);
  return { state, rpc, call, step, stop: () => child.kill() };
}
const tokenOf = launch => launch.match(/token 填「([0-9a-f]+)」/)[1];
const blind = outcome => `【结果题】${outcome.options.map((o, i) => `${o.label}：${[10, 20, 40, 20, 10][i]}%`).join('　')}\n理由：F-1 与 F-10\n`
  + [1, 2, 3].map(n => `【驱动 ${n}】主张${n}\n依据：F-1\n我的预测：二十个交易日内某区间（假设）\n什么情况说明我错了：跌破某价位\n对结果题的影响：抬高 C 档\n重要性：3`).join('\n');
const review = v => `【审查 结果题】结论：${v}\n说明：F-1 与 F-4 不支持这样的偏移。`;
const FORECAST = '【答复 1】仍坚持\n理由：F-9 不支持。\n分歧类型：预测\n可观察量：20 个交易日后的收盘价\n我的预测：落在 C 档\n判定数据：日K收盘价；发布方：上海证券交易所；可判定日期：2027-01-08';

/** Runs blind answers and the given reviews; returns the server and helpers at the start of the next stage. */
async function upToReviews(verdicts) {
  const server = startServer();
  await server.rpc('initialize', { protocolVersion: '2025-06-18' });
  const opened = await server.call('start_meeting', { code: '600519', horizon_days: 20, topic: '茅台一个月', roles: ROLES });
  assert.equal(opened.isError, false, opened.text);
  const id = JSON.parse(readFileSync(join(server.state, 'current.json'), 'utf8')).id;
  const outcome = JSON.parse(readFileSync(join(server.state, 'meetings', id, 'outcome.json'), 'utf8'));
  let s = await server.step();
  assert.equal(s.stage, 'research');
  for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: '没有找到可用的事实。' })).isError, false);
  s = await server.step();
  for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: blind(outcome) })).isError, false);
  s = await server.step();
  assert.equal(s.stage, 'review');
  for (const l of s.launches) assert.equal((await server.call('submit', { token: tokenOf(l.launch), text: review(verdicts[l.member]) })).isError, false);
  return { server, id };
}
const launched = s => s.launches.map(l => l.member);
const briefOf = async (server, l) => (await server.call('get_brief', { token: tokenOf(l.launch) })).text;

test('no problem: no response; concede: no reply; partial concession goes back and the reviewer still insists', async () => {
  // 甲 reviews 乙 (no problem), 乙 reviews 丙 (problem), 丙 reviews 甲 (problem).
  const { server, id } = await upToReviews({ 甲: '没问题', 乙: '有问题', 丙: '有问题' });
  try {
    let s = await server.step();
    assert.equal(s.stage, 'response');
    assert.deepEqual(launched(s), ['甲', '丙'], '乙 had no problem found and is not asked to respond');
    const by = Object.fromEntries(s.launches.map(l => [l.member, l]));
    const brief = await briefOf(server, by.甲);
    assert.ok(brief.includes('以下是你先前的完整答案及同事意见，请逐条判断。'), 'Java wording');
    assert.ok(brief.includes('部分承认须用“保留：”明确保留的具体内容'));
    assert.ok(brief.includes(review('有问题')), 'the review the author answers');
    assert.equal((await server.call('submit', { token: tokenOf(by.丙.launch), text: '【回应 1】承认\n理由：F-4 确实不支持。' })).isError, false);
    const bad = await server.call('submit', { token: tokenOf(by.甲.launch), text: '【回应 1】部分承认\n理由：F-2 说明一部分。' });
    assert.equal(bad.isError, true);
    assert.match(bad.text, /保留/);
    assert.equal((await server.call('submit', { token: tokenOf(by.甲.launch), text: '【回应 1】部分承认\n理由：F-2 说明一部分。\n保留：C 档 40% 不变' })).isError, false);

    s = await server.step();
    assert.equal(s.stage, 'reply');
    assert.deepEqual(launched(s), ['丙'], 'only the reviewer of the author who partly conceded');
    const reply = await briefOf(server, s.launches[0]);
    assert.ok(reply.includes('作者对你的以下质疑没有完全承认（坚持或部分承认）。'), 'Java wording');
    assert.ok(reply.includes('作者回应：部分承认') && reply.includes('作者保留：C 档 40% 不变'));
    const token = tokenOf(s.launches[0].launch);
    assert.match((await server.call('submit', { token, text: '【答复 1】仍坚持\n理由：不对。' })).text, /分歧类型/);
    assert.match((await server.call('submit', { token, text: FORECAST.replace('2027-01-08', '下个月') })).text, /可判定日期/);
    assert.equal((await server.call('submit', { token, text: FORECAST })).isError, false);

    assert.equal((await server.step()).action, 'finalize');
    assert.equal((await server.call('finalize')).isError, false);
    const report = readFileSync(join(server.state, 'meetings', id, 'report.md'), 'utf8');
    assert.match(report, /甲：最终分歧（预测）/);
    assert.match(report, /乙：经审查成立/);
    assert.match(report, /丙：经审查修正/);
    assert.match(report, /审查结论是没问题，不需要回应/);
    assert.ok(report.includes(FORECAST));
    const pane = buildPaneData({ stateDir: server.state });
    assert.deepEqual(pane.members.map(m => m.final), ['最终分歧', '经审查成立', '经审查修正']);
    assert.equal(pane.members[0].reply.disputeType, '预测');
    assert.equal(pane.members[1].texts.response, null);
  } finally { server.stop(); }
});

test('an author who insists goes back to the reviewer, who withdraws', async () => {
  const { server, id } = await upToReviews({ 甲: '有问题', 乙: '没问题', 丙: '没问题' });
  try {
    let s = await server.step();
    assert.deepEqual(launched(s), ['乙']);
    assert.equal((await server.call('submit', { token: tokenOf(s.launches[0].launch), text: '【回应 1】坚持\n理由：F-2 支持原判断。' })).isError, false);
    s = await server.step();
    assert.equal(s.stage, 'reply');
    assert.deepEqual(launched(s), ['甲']);
    assert.equal((await server.call('submit', { token: tokenOf(s.launches[0].launch), text: '【答复 1】撤回\n理由：作者用 F-2 说清楚了。' })).isError, false);
    assert.equal((await server.step()).action, 'finalize');
    await server.call('finalize');
    const report = readFileSync(join(server.state, 'meetings', id, 'report.md'), 'utf8');
    assert.match(report, /乙：经审查成立/);
    assert.deepEqual(buildPaneData({ stateDir: server.state }).members.map(m => m.final), ['经审查成立', '经审查成立', '经审查成立']);
  } finally { server.stop(); }
});

test('when every review finds no problem, the meeting goes straight to the report', async () => {
  const { server } = await upToReviews({ 甲: '没问题', 乙: '没问题', 丙: '没问题' });
  try {
    assert.equal((await server.step()).action, 'finalize');
    assert.equal((await server.call('finalize')).isError, false);
  } finally { server.stop(); }
});
