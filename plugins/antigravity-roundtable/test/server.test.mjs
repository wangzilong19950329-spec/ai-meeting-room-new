// The meeting server end to end over MCP stdio: a member's blind answer is checked by the bundled script, with
// only node on PATH (no Java), and the server offers no test-only tools.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { createInterface } from 'node:readline';

const ROOT = new URL('..', import.meta.url).pathname;
const edge = readFileSync(join(ROOT, 'test/fixtures/blind-edge-cases.jsonl'), 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l));
const valid = edge.find(c => c.id === 'edge-valid-base');

function meetingData() {
  const dir = mkdtempSync(join(tmpdir(), 'rt-data-'));
  writeFileSync(join(dir, 'outcome.json'), JSON.stringify(valid.outcome));
  for (const m of ['甲', '乙', '丙']) {
    writeFileSync(join(dir, `${m}.visible.txt`), valid.visible.join('\n') + '\n');
    writeFileSync(join(dir, `${m}.prompt.txt`), '【问题卡】测试议题\n【事实底稿】\n' + valid.visible.map(id => `${id} [测试] 一条材料`).join('\n') + '\n');
    writeFileSync(join(dir, `${m}.system.txt`), '测试角色');
  }
  return dir;
}

function startServer() {
  const child = spawn(process.execPath, [join(ROOT, 'server.mjs')], {
    env: { HOME: process.env.HOME, PATH: dirname(process.execPath), PLUGIN_DATA: mkdtempSync(join(tmpdir(), 'rt-state-')),
      ROUNDTABLE_DATA: meetingData() },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  const waiting = new Map(); let next = 1;
  createInterface({ input: child.stdout }).on('line', line => {
    const msg = JSON.parse(line); waiting.get(msg.id)?.(msg); waiting.delete(msg.id);
  });
  const rpc = (method, params = {}) => new Promise(resolve => {
    const id = next++; waiting.set(id, resolve); child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
  });
  const call = async (name, args = {}) => (await rpc('tools/call', { name, arguments: args })).result;
  return { rpc, call, stop: () => child.kill() };
}

test('blind answers are checked by the bundled script, without Java', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    const step = JSON.parse((await server.call('next_step')).content[0].text);
    assert.equal(step.action, 'launch_members');
    const token = step.launches.find(l => l.member === '甲').launch.match(/token 填「([0-9a-f]+)」/)[1];

    const bad = await server.call('submit', { token, text: '我觉得会涨。' });
    assert.equal(bad.isError, true, bad.content[0].text);
    assert.match(bad.content[0].text, /结果题必须恰好出现一次，当前 0 次；驱动必须为 3–5 个/);
    assert.match(bad.content[0].text, /以下文字程序没有读到/);

    const good = await server.call('submit', { token, text: valid.reply });
    assert.equal(good.isError, false, good.content[0].text);
    assert.match(good.content[0].text, /已收下议员「甲」的盲答/);
  } finally {
    server.stop();
  }
});

test('the server lists only meeting tools', async () => {
  const server = startServer();
  try {
    await server.rpc('initialize', { protocolVersion: '2025-06-18' });
    const names = (await server.rpc('tools/list')).result.tools.map(t => t.name).sort();
    assert.deepEqual(names, ['finalize', 'get_brief', 'next_step', 'submit']);
  } finally {
    server.stop();
  }
});
