// The side pane as Antigravity runs it: the sidecar serves the v3 page and data.json built from the live meeting
// files, and a submission accepted after the first read shows up on the next read; the page polls every few seconds.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync, mkdirSync } from 'node:fs';
import { createServer } from 'node:net';
import { join } from 'node:path';
import { tmpdir } from 'node:os';

const ROOT = new URL('..', import.meta.url).pathname;
const edge = readFileSync(join(ROOT, 'test/fixtures/blind-edge-cases.jsonl'), 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l));
const valid = edge.find(c => c.id === 'edge-valid-base');

const freePort = () => new Promise(resolve => { const s = createServer().listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => resolve(p)); }); });
async function get(url, tries = 50) {
  for (let i = 0; ; i++) {
    try { return await fetch(url); } catch (e) { if (i >= tries) throw e; await new Promise(r => setTimeout(r, 100)); }
  }
}

test('the pane serves the v3 page and live data', async () => {
  const state = mkdtempSync(join(tmpdir(), 'pane-srv-state-'));
  const dir = join(state, 'meetings', 'm1');
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(state, 'current.json'), JSON.stringify({ id: 'm1' }));
  writeFileSync(join(dir, 'outcome.json'), JSON.stringify(valid.outcome));
  for (const m of ['甲', '乙', '丙']) {
    writeFileSync(join(dir, `${m}.prompt.txt`), '议题：测试\nF-1 [测试] 材料\n');
    writeFileSync(join(dir, `${m}.system.txt`), `你是「角色${m}」。`);
  }
  const write = accepted => writeFileSync(join(dir, 'meeting.json'), JSON.stringify({ stage: 'blind', tokens: {}, accepted, attempts: {}, done: false }));
  write({ 'blind:甲': valid.reply });
  const port = await freePort();
  const child = spawn(process.execPath, [join(ROOT, 'sidecars/meeting_pane/main.mjs')], {
    env: { HOME: mkdtempSync(join(tmpdir(), 'pane-home-')), PATH: process.env.PATH, PLUGIN_DATA: state, ANTIGRAVITY_SIDECAR_WEB_PORT: String(port) },
    stdio: 'ignore',
  });
  try {
    const page = await (await get(`http://127.0.0.1:${port}/`)).text();
    assert.match(page, /data-tab|aria-label="视图"/, 'v3 page with view tabs');
    assert.match(page, /fetch\('data\.json'/);
    assert.match(page, /setInterval\(poll, \d{3,4}\)/, 'page polls for new data');
    assert.doesNotMatch(page, /fonts\.googleapis|https?:\/\//, 'no external resources');

    const first = await (await get(`http://127.0.0.1:${port}/data.json`)).json();
    assert.deepEqual(first.members.map(m => m.blind && m.m), ['甲', null, null]);

    write({ 'blind:甲': valid.reply, 'blind:乙': valid.reply });
    const second = await (await get(`http://127.0.0.1:${port}/data.json`)).json();
    assert.deepEqual(second.members.map(m => m.blind && m.m), ['甲', '乙', null]);
  } finally {
    child.kill();
  }
});
