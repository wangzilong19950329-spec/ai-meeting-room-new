// Parity with the Java blind-answer parser (SectionedChineseAnswerParser.blind): every case carries the verdict
// Java gave it ({error, defects, answers, drivers}), and the script must give exactly the same.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { homedir } from 'node:os';
import { parseBlind } from '../lib/blind-parser.mjs';

const HERE = new URL('.', import.meta.url).pathname;
const load = path => readFileSync(path, 'utf8').split('\n').filter(line => line.trim()).map(line => JSON.parse(line));
const run = c => JSON.parse(JSON.stringify(parseBlind(c.reply, c.outcome, new Set(c.visible), c.memberId)));

// Synthetic replies aimed at Java/JavaScript differences (line terminators, \s, trim/strip/isBlank, Markdown layer).
for (const c of load(join(HERE, 'fixtures/blind-edge-cases.jsonl'))) {
  test(c.id, () => assert.deepStrictEqual(run(c), c.expected));
}

// Every stored blind reply of meetings 108 and 110 plus the 2026-12-06 format experiment. Kept out of the public
// repository; runs where the local corpus exists.
const CORPUS = process.env.ROUNDTABLE_PARITY_CORPUS
  || join(homedir(), '.aimeeting-room/experiments/plugin-blind-parity/corpus.jsonl');
const corpus = existsSync(CORPUS) ? load(CORPUS) : [];
test('real-reply corpus is present', { skip: corpus.length ? false : `no corpus at ${CORPUS}` }, () => {
  assert.ok(corpus.length >= 71, `corpus has ${corpus.length} cases`);
});
for (const c of corpus) {
  test(c.id, () => assert.deepStrictEqual(run(c), c.expected));
}
