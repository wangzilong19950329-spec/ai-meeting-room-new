// The blind-answer brief, ported from Java RoundtableV2Service (memberSystem, cardAndFacts in its crux form,
// cruxAnswerPrompt): the same card and facts must give the same text to the character. Synthetic cases carry what
// the current Java code built (every fact-label branch); real cases, kept outside this public repository, carry the
// text Java actually sent members in meetings 108 and 110.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { homedir } from 'node:os';
import { blindBrief, COPY_MARKERS } from '../lib/brief.mjs';

const HERE = new URL('.', import.meta.url).pathname;
const load = path => readFileSync(path, 'utf8').split('\n').filter(l => l.trim()).map(l => JSON.parse(l));

for (const c of load(join(HERE, 'fixtures/brief-cases.jsonl'))) {
  test(`java: ${c.id}`, () => assert.deepStrictEqual(blindBrief(c), c.expected));
}

// Calls sent before 2026-12-07 predate the sentence asking members to copy the markers (commit 1d22a03); for those
// the text must match once that one sentence is taken out.
const REAL = process.env.ROUNDTABLE_BRIEF_REAL || join(homedir(), '.aimeeting-room/experiments/plugin-brief-parity/real-cases.jsonl');
for (const c of existsSync(REAL) ? load(REAL) : []) {
  test(`sent: ${c.id}`, () => {
    const ours = blindBrief(c);
    assert.equal(ours.system, c.expected.system);
    const sentWithMarkers = c.expected.prompt.includes(COPY_MARKERS);
    assert.equal(sentWithMarkers ? ours.prompt : ours.prompt.replace(COPY_MARKERS, ''), c.expected.prompt);
  });
}
