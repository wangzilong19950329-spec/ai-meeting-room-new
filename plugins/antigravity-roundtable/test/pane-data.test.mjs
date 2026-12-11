// Pane data built from the live meeting files: the same as the v3 prototype computed for the 2026-12-08 meeting,
// and correct mid-meeting (stages not reached yet are null, the actual model of each seat comes from the hook log).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, existsSync, readFileSync, mkdirSync, copyFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir, homedir } from 'node:os';
import { buildPaneData } from '../lib/pane-data.mjs';

const ROOT = new URL('..', import.meta.url).pathname;
const edge = readFileSync(join(ROOT, 'test/fixtures/blind-edge-cases.jsonl'), 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l));
const valid = edge.find(c => c.id === 'edge-valid-base');
const jsonl = rows => rows.map(r => JSON.stringify(r)).join('\n') + '\n';

// The pane reads the current meeting (current.json -> meetings/<id>/); the hook log stays at the top of the state
// directory, shared by all meetings, and only this meeting's seat tokens count.
function writeState(state, { accepted, stage = 'blind', done = false, tokens = {}, events = [], hooks = [], material = syntheticMaterial }) {
  const id = '20261210-010000-sh600519';
  const dir = join(state, 'meetings', id);
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(state, 'current.json'), JSON.stringify({ id }));
  writeFileSync(join(dir, 'meeting.json'), JSON.stringify({ stage, tokens, accepted, attempts: {}, done }));
  writeFileSync(join(dir, 'events.jsonl'), jsonl(events));
  writeFileSync(join(state, 'hook-verdicts.jsonl'), jsonl(hooks));
  material(dir);
  return dir;
}

function syntheticMaterial(dir) {
  writeFileSync(join(dir, 'outcome.json'), JSON.stringify(valid.outcome));
  const lines = { 甲: ['F-1', 'F-2', 'L-1'], 乙: ['F-1', 'F-3'], 丙: ['F-1', 'G-1'] };
  for (const [m, ids] of Object.entries(lines)) {
    writeFileSync(join(dir, `${m}.prompt.txt`), '【问题卡】\n议题：测试议题\n【事实底稿】\n' + ids.map(id => `${id} [测试] 材料 ${id}`).join('\n') + '\n');
    writeFileSync(join(dir, `${m}.system.txt`), `你是「角色${m}」，参加一场圆桌研判。`);
  }
}

test('mid-meeting: stages not reached are null and each seat shows the model the hook saw', () => {
  const state = mkdtempSync(join(tmpdir(), 'pane-state-'));
  const tokens = { t1: { stage: 'blind', member: '甲' }, t2: { stage: 'blind', member: '乙' }, t3: { stage: 'blind', member: '丙' } };
  writeState(state, {
    tokens, accepted: { 'blind:甲': valid.reply },
    events: [{ at: '2026-12-10T01:00:00.000Z', type: 'get_brief', stage: 'blind', member: '甲', part: 1, of: 1 },
      { at: '2026-12-10T01:01:00.000Z', type: 'submit', stage: 'blind', member: '甲', attempt: 1, accepted: true }],
    hooks: [{ tool: 'call_mcp_tool', sub: 'get_brief', member: true, model: 'gemini-test-pro', token: 't1' },
      { tool: 'call_mcp_tool', sub: 'get_brief', member: true, model: 'claude-test', args: JSON.stringify({ Arguments: { token: 't2' } }) },
      { tool: 'call_mcp_tool', sub: 'next_step', member: false, model: 'coordinator-model' },
      { tool: 'call_mcp_tool', sub: 'get_brief', member: true, model: 'model-of-another-meeting', token: 'old-meeting-token' }],
  });
  const d = buildPaneData({ stateDir: state });
  assert.deepEqual(d.status, { stage: 'blind', done: false, needs: { response: [], reply: [] } }, 'nobody needs to respond before any review');
  const [jia, yi, bing] = d.members;
  assert.deepEqual(jia.blind, [5, 25, 40, 22, 8]);
  assert.equal(jia.texts.blind, valid.reply);
  assert.equal(jia.texts.review, null);
  assert.equal(yi.blind, null);
  assert.equal(yi.texts.blind, null);
  assert.deepEqual([jia.model, yi.model, bing.model], ['gemini-test-pro', 'claude-test', null]);
  assert.deepEqual([jia.agent, jia.tier, yi.agent, yi.tier], ['roundtable-seat-pro', 'pro 档', 'roundtable-seat-inherit', '随对话模型']);
  assert.deepEqual(d.modelsSeen, ['claude-test', 'gemini-test-pro']);
  const f1 = d.facts.find(f => f.id === 'F-1');
  assert.deepEqual(f1.seenBy, ['甲', '乙', '丙']);
  assert.deepEqual(f1.citedBy, { 甲: ['blind'] });
  assert.deepEqual(d.facts.find(f => f.id === 'G-1').seenBy, ['丙']);
  assert.equal(d.timeline.length, 2);
});

test('after responses: stance and a revised distribution are read from the response', () => {
  const state = mkdtempSync(join(tmpdir(), 'pane-state-'));
  const review = '【审查 结果题】结论：有问题\n说明：F-1 不支持这么高的 C 档。';
  const accepted = {};
  for (const m of ['甲', '乙', '丙']) { accepted[`blind:${m}`] = valid.reply; accepted[`review:${m}`] = review; }
  accepted['response:甲'] = '【回应 1】部分承认\n理由：F-1 确实偏弱。\n修订后的结果题：跌幅超过33%：6%　下跌11%–33%：27%　在±11%以内：37%　上涨11%–33%：22%　涨幅超过33%：8%';
  accepted['response:乙'] = '【回应 1】坚持\n理由：F-3 仍然成立。';
  writeState(state, { accepted, stage: 'response' });
  const d = buildPaneData({ stateDir: state });
  const [jia, yi, bing] = d.members;
  assert.equal(jia.stance, '部分承认');
  assert.deepEqual(jia.revised, [6, 27, 37, 22, 8]);
  assert.equal(yi.stance, '坚持');
  assert.equal(yi.revised, null);
  assert.equal(bing.stance, null);
  assert.equal(jia.reviews, '乙');
});

test('no meeting yet', () => {
  assert.deepEqual(buildPaneData({ stateDir: mkdtempSync(join(tmpdir(), 'pane-empty-')) }), { empty: true });
});

// The 2026-12-08 meeting the v3 prototype was built from. Its original plugin_data was deleted when rt-probe2 was
// uninstalled, so the state is rebuilt from the prototype's data.json (texts, events) and the run notes (seat models).
// Local only: the meeting material stays out of the public repository.
const PROTO = process.env.ROUNDTABLE_PANE_PROTOTYPE
  || join(homedir(), '.aimeeting-room/experiments/plugin-ag-probe/pane-prototype/data.json');
const DATA = join(ROOT, 'data');
const local = existsSync(PROTO) && existsSync(join(DATA, 'outcome.json'));
test('same data as the v3 prototype for the 2026-12-08 meeting', { skip: local ? false : 'prototype data or meeting material missing' }, () => {
  const proto = JSON.parse(readFileSync(PROTO, 'utf8'));
  const state = mkdtempSync(join(tmpdir(), 'pane-proto-'));
  const accepted = {};
  for (const m of proto.members) for (const [s, t] of Object.entries(m.texts)) accepted[`${s}:${m.m}`] = t;
  const model = { 甲: 'gemini-4-hydrogen-tiered-xhigh', 乙: 'claude-sonnet-5-5-medium', 丙: 'claude-sonnet-5-5-medium' };
  writeState(state, { accepted, stage: null, done: true, tokens: { a: { stage: 'blind', member: '甲' }, b: { stage: 'blind', member: '乙' }, c: { stage: 'blind', member: '丙' } },
    events: proto.timeline, hooks: [['a', '甲'], ['b', '乙'], ['c', '丙']].map(([token, m]) => ({ tool: 'call_mcp_tool', sub: 'get_brief', member: true, model: model[m], token })),
    material: dir => { for (const f of readdirSync(DATA)) copyFileSync(join(DATA, f), join(dir, f)); } });
  const d = buildPaneData({ stateDir: state });
  const rename = { 'rt-seat-neon': 'roundtable-seat-pro', 'rt-seat-sonnet': 'roundtable-seat-inherit' };
  assert.deepStrictEqual(d.outcome, proto.outcome);
  assert.deepStrictEqual(d.facts, proto.facts);
  assert.deepStrictEqual(d.timeline, proto.timeline);
  assert.deepStrictEqual(d.modelsSeen, proto.modelsSeen);
  // kept / reply / final and texts.reply came with the reviewer-reply stage (2026-12-11); the prototype predates them.
  // research and texts.research came with 3b (2026-12-11).
  const prototypeFields = ({ tier, model, kept, reply, final, research, texts: { reply: written, research: notes, ...texts }, ...rest }) => ({ ...rest, texts });
  assert.deepStrictEqual(d.members.map(prototypeFields), proto.members.map(m => ({ ...m, agent: rename[m.agent] })));
  for (const m of d.members) assert.ok(['经审查成立', '经审查修正', '最终分歧', '未回应'].includes(m.final), m.final);
  assert.deepStrictEqual(d.members.map(m => m.model), [model.甲, model.乙, model.丙]);
});
