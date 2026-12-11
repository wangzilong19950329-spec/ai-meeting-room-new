// The meeting pane as an MCP App (Antigravity's mcp-app-development skill, SEP-1865): start_meeting carries a ui://
// view with an aux_pane entrypoint, so Antigravity opens the side pane by itself as soon as the call finishes, also in
// the middle of a turn (probe of 2026-12-11; a link the coordinator was asked to pass on was dropped in a real meeting).
// The view reads the live meeting through the app-only tool pane_data every 3 seconds, since the app's CSP blocks
// fetch. Entrypoint launches (the side pane's "+" menu) call start_meeting with {}: that shows the current meeting and
// opens or abandons nothing. The old sidecar pane is gone, so there is one pane.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync, mkdirSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createInterface } from 'node:readline';
import { buildPaneData } from '../lib/pane-data.mjs';

const ROOT = new URL('..', import.meta.url).pathname;
const MCP_APP = 'text/html;profile=mcp-app';
const edge = readFileSync(join(ROOT, 'test/fixtures/blind-edge-cases.jsonl'), 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l));
const valid = edge.find(c => c.id === 'edge-valid-base');

function startServer() {
  const state = mkdtempSync(join(tmpdir(), 'rt-pane-state-'));
  const child = spawn(process.execPath, [join(ROOT, 'server.mjs')], {
    env: { HOME: process.env.HOME, PATH: dirname(process.execPath), PLUGIN_DATA: state }, stdio: ['pipe', 'pipe', 'pipe'],
  });
  const waiting = new Map(); let next = 1;
  createInterface({ input: child.stdout }).on('line', line => { const msg = JSON.parse(line); waiting.get(msg.id)?.(msg); waiting.delete(msg.id); });
  const rpc = (method, params = {}) => new Promise(resolve => {
    const id = next++; waiting.set(id, resolve); child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
  });
  const call = async (name, args = {}) => (await rpc('tools/call', { name, arguments: args })).result;
  return { state, rpc, call, stop: () => child.kill() };
}

/** A meeting in its blind stage, written the way the server writes it (no card: the pane does not need one). */
function writeMeeting(state, accepted) {
  const dir = join(state, 'meetings', 'm1');
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(state, 'current.json'), JSON.stringify({ id: 'm1' }));
  writeFileSync(join(dir, 'outcome.json'), JSON.stringify(valid.outcome));
  for (const m of ['甲', '乙', '丙']) {
    writeFileSync(join(dir, `${m}.prompt.txt`), '议题：测试\nF-1 [测试] 材料\n');
    writeFileSync(join(dir, `${m}.system.txt`), `你是「角色${m}」。`);
  }
  writeFileSync(join(dir, 'meeting.json'), JSON.stringify({ id: 'm1', stage: 'blind', tokens: {}, accepted, attempts: {}, done: false }));
  return dir;
}

test('start_meeting carries the meeting view with an aux_pane entrypoint; pane_data is for the view only', async () => {
  const server = startServer();
  try {
    const init = (await server.rpc('initialize', { protocolVersion: '2025-06-18' })).result;
    assert.ok(init.capabilities.resources, 'the server declares resources, where the view lives');
    const tools = (await server.rpc('tools/list')).result.tools;
    const start = tools.find(t => t.name === 'start_meeting');
    assert.match(start._meta?.ui?.resourceUri || '', /^ui:\/\//);
    const entry = start._meta['com.google.antigravity/ui']?.entrypoints?.find(e => e.type === 'aux_pane');
    assert.ok(entry?.title, 'an aux_pane entrypoint with a title');
    assert.equal(start.inputSchema.required, undefined, 'entrypoint launches call it with {}, so no argument is required');
    const pane = tools.find(t => t.name === 'pane_data');
    assert.deepEqual(pane?._meta?.ui?.visibility, ['app'], 'pane_data is hidden from the model');
    for (const t of tools.filter(t => t.name !== 'pane_data')) {
      const v = t._meta?.ui?.visibility;
      assert.ok(!v || v.includes('model'), `${t.name} stays visible to the model`);
    }
  } finally { server.stop(); }
});

test('the view is an MCP App page that reads the meeting through pane_data, with nothing from the network', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    const uri = (await server.rpc('tools/list')).result.tools.find(t => t.name === 'start_meeting')._meta.ui.resourceUri;
    const listed = (await server.rpc('resources/list')).result.resources;
    assert.deepEqual(listed.filter(r => r.uri === uri).map(r => r.mimeType), [MCP_APP]);
    const content = (await server.rpc('resources/read', { uri })).result.contents[0];
    assert.equal(content.uri, uri);
    assert.equal(content.mimeType, MCP_APP);
    const page = content.text;
    assert.match(page, /aria-label="视图"/, 'the v3 page with its view tabs');
    for (const s of ["'ui/initialize'", "'ui/notifications/initialized'", "'tools/call'", "'pane_data'"]) assert.ok(page.includes(s), `the page speaks ${s}`);
    assert.match(page, /setInterval\(poll, 3000\)/, 'the page polls every 3 seconds');
    assert.doesNotMatch(page, /fetch\(|data\.json/, 'no fetch: the app CSP blocks it');
    assert.doesNotMatch(page, /https?:\/\//, 'no external resources');
    const scripts = [...page.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(m => m[1]);
    assert.ok(scripts.length > 0);
    for (const s of scripts) assert.doesNotThrow(() => new Function(s), 'the page script compiles (a clash would leave the pane blank)');
    assert.ok((await server.rpc('resources/read', { uri: 'ui://roundtable/other.html' })).error, 'an unknown view is an error');
  } finally { server.stop(); }
});

test('pane_data gives the live meeting; start_meeting with {} shows it and opens or abandons nothing', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    assert.equal((await server.call('pane_data')).structuredContent.empty, true, 'before any meeting');
    const none = await server.call('start_meeting', {});
    assert.equal(none.isError, false);
    assert.match(none.content[0].text, /还没有会议/);
    assert.equal(existsSync(join(server.state, 'current.json')), false, '{} opens no meeting');

    const dir = writeMeeting(server.state, { 'blind:甲': valid.reply });
    const first = (await server.call('pane_data')).structuredContent;
    assert.deepStrictEqual(first, JSON.parse(JSON.stringify(buildPaneData({ stateDir: server.state }))));
    assert.deepEqual(first.members.map(m => m.blind && m.m), ['甲', null, null]);
    writeMeeting(server.state, { 'blind:甲': valid.reply, 'blind:乙': valid.reply });
    const second = (await server.call('pane_data')).structuredContent;
    assert.deepEqual(second.members.map(m => m.blind && m.m), ['甲', '乙', null], 'an accepted answer shows on the next read');

    const before = readFileSync(join(dir, 'meeting.json'), 'utf8');
    const shown = await server.call('start_meeting', {});
    assert.equal(shown.isError, false);
    assert.match(shown.content[0].text, /m1/);
    assert.equal(JSON.parse(readFileSync(join(server.state, 'current.json'), 'utf8')).id, 'm1');
    assert.equal(readFileSync(join(dir, 'meeting.json'), 'utf8'), before, 'the meeting in progress is untouched');
  } finally { server.stop(); }
});

test('one pane: the old sidecar pane is gone', () => {
  assert.equal(existsSync(join(ROOT, 'sidecars')), false);
});
