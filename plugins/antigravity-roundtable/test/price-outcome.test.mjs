// Parity with the Java price outcome (PriceSeriesOutcome.question, StockMeetingDomain.referenceFact and the bar
// facts of hongKongFacts): every case carries what Java produced from the same bars, and the script must match it
// to the last digit. Synthetic series only; real Tencent series are checked where the local copy exists.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { homedir } from 'node:os';
import { buildPriceOutcome } from '../lib/stock-facts.mjs';

const HERE = new URL('.', import.meta.url).pathname;
const load = path => readFileSync(path, 'utf8').split('\n').filter(l => l.trim()).map(l => JSON.parse(l));
const run = c => JSON.parse(JSON.stringify(buildPriceOutcome({
  bars: c.bars.map(([date, close, high]) => ({ date, close, high })), horizon: c.horizon, symbol: c.symbol,
  source: c.source, adjusted: c.adjusted, currency: '港元',
})));

for (const c of load(join(HERE, 'fixtures/price-cases.jsonl'))) {
  test(c.id, () => assert.deepStrictEqual(run(c), c.expected));
}

const REAL = process.env.ROUNDTABLE_PRICE_REAL || join(homedir(), '.aimeeting-room/experiments/price-outcome-parity/real-cases.jsonl');
for (const c of existsSync(REAL) ? load(REAL) : []) {
  test(c.id, () => assert.deepStrictEqual(run(c), c.expected));
}
