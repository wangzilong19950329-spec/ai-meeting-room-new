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

// In meeting 20261211-090939-hk09988 all three members read "程序按腾讯不复权日K计算" as Tencent Holdings' history and
// discounted the reference class; the label now says the bars are this stock's own and names Tencent only as the channel.
test('the reference class says it is this stock\'s own history', () => {
  const base = load(join(HERE, 'fixtures/price-cases.jsonl'))[0];
  for (const [source, adjusted, kind] of [['腾讯证券', true, '前复权'], ['腾讯证券（不复权）', false, '不复权']]) {
    const { referenceFact } = run({ ...base, source, adjusted });
    assert.ok(referenceFact.question.startsWith('历史参照（本股近'), referenceFact.question);
    assert.ok(referenceFact.question.includes(`程序按本股${kind}日K计算`), referenceFact.question);
    assert.ok(referenceFact.question.endsWith('日K取自腾讯证券行情接口）'), referenceFact.question);
    assert.ok(!/按腾讯|腾讯(前|不)复权/.test(referenceFact.statement), referenceFact.statement);
  }
});

const REAL = process.env.ROUNDTABLE_PRICE_REAL || join(homedir(), '.aimeeting-room/experiments/price-outcome-parity/real-cases.jsonl');
for (const c of existsSync(REAL) ? load(REAL) : []) {
  test(c.id, () => assert.deepStrictEqual(run(c), c.expected));
}
