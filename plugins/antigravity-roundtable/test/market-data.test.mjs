// Tencent daily bars as the Java EastmoneyMarketDataService.fetchTencentKlines fetches them, against a fake
// Tencent: paging backwards to fill the window, Hong Kong served unadjusted, refusals on bad series, the bar of
// a session not yet settled dropped, and an honest User-Agent.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { normalizeStock, fetchDailyBars, settledBars, USER_AGENT } from '../lib/market-data.mjs';

function tradingDays(n, end) {
  const out = [], d = new Date(end + 'T00:00:00Z');
  while (out.length < n) { if (d.getUTCDay() % 6) out.unshift(d.toISOString().slice(0, 10)); d.setUTCDate(d.getUTCDate() - 1); }
  return out;
}
const priceOf = date => (10 + (Date.parse(date + 'T00:00:00Z') / 86400000 % 997) / 100).toFixed(3);
const minus1 = date => new Date(Date.parse(date + 'T00:00:00Z') - 86400000).toISOString().slice(0, 10);
// Rows as Tencent sends them: strings, sometimes with an extra element after the six used.
const rows = dates => dates.map(date => [date, priceOf(date), priceOf(date), '11.000', '9.000', '1000', { note: 'extra field' }]);

/** Fake Tencent over a full history; serves at most `cap` bars ending at the requested end date. */
function fakeTencent({ instrument, dates, series = 'qfqday', cap = 640 }) {
  const calls = [];
  const fetchImpl = async (url, init) => {
    const u = new URL(url);
    calls.push({ endpoint: u.origin + u.pathname, param: u.searchParams.get('param'), ua: init?.headers?.['User-Agent'] });
    const [, , , end, count] = u.searchParams.get('param').split(',');
    const upto = end ? dates.filter(d => d <= end) : dates;
    const served = upto.slice(-Math.min(Number(count), cap));
    return new Response(JSON.stringify({ code: 0, data: { [instrument]: { [series]: rows(served) } } }), { status: 200 });
  };
  return { fetchImpl, calls };
}

test('stock codes normalise like the Java domain', () => {
  assert.deepEqual(normalizeStock('600519'), { symbol: '600519', market: 'sh' });
  assert.deepEqual(normalizeStock('000001'), { symbol: '000001', market: 'sz' });
  assert.deepEqual(normalizeStock('830799'), { symbol: '830799', market: 'bj' });
  assert.deepEqual(normalizeStock('9988.HK'), { symbol: '09988', market: 'hk' });
  assert.deepEqual(normalizeStock('700', 'hk'), { symbol: '00700', market: 'hk' });
  assert.deepEqual(normalizeStock(' 09988 '), { symbol: '09988', market: 'hk' });
  assert.equal(normalizeStock('AAPL'), null);
  assert.equal(normalizeStock('123456'), null);
});

test('A shares: forward-adjusted pages fill the window, oldest first, no repeats', async () => {
  const dates = tradingDays(2000, '2026-12-04');
  const { fetchImpl, calls } = fakeTencent({ instrument: 'sh600519', dates });
  const got = await fetchDailyBars({ symbol: '600519', market: 'sh' }, { limit: 1300, fetchImpl, today: '2026-12-10' });
  // Java asks for at least 30 bars per page and does not trim, so the window ends a little over the limit.
  assert.equal(got.bars.length, 1310);
  assert.deepEqual(got.bars.map(b => b.date), dates.slice(-1310));
  assert.equal(got.adjusted, true);
  assert.equal(got.source, '腾讯证券');
  assert.deepEqual(got.bars.at(-1), { date: '2026-12-04', open: priceOf('2026-12-04'), close: priceOf('2026-12-04'), high: '11.000', low: '9.000', volume: '1000' });
  assert.deepEqual(calls.map(c => c.param), ['sh600519,day,,,1300,qfq', `sh600519,day,,${minus1(dates.at(-640))},660,qfq`, `sh600519,day,,${minus1(dates.at(-1280))},30,qfq`]);
  assert.ok(calls.every(c => c.ua === USER_AGENT) && !/Mozilla/.test(USER_AGENT));
  // Tencent's WAF has refused web.ifzq.gtimg.cn's fqkline path since 2026-12-10; the same interface on
  // ifzq.gtimg.cn served identical bars (user decision to switch, 2026-12-10).
  assert.ok(calls.every(c => c.endpoint === 'https://ifzq.gtimg.cn/appstock/app/fqkline/get'), JSON.stringify(calls.map(c => c.endpoint)));
});

test('Hong Kong: Tencent serves only unadjusted bars, said so in the source', async () => {
  const dates = tradingDays(700, '2026-12-04');
  const { fetchImpl } = fakeTencent({ instrument: 'hk09988', dates, series: 'day' });
  const got = await fetchDailyBars({ symbol: '09988', market: 'hk' }, { limit: 1300, fetchImpl, today: '2026-12-10' });
  assert.equal(got.adjusted, false);
  assert.equal(got.source, '腾讯证券（不复权）');
  assert.equal(got.bars.length, 700);
});

test('bad series are refused, not repaired', async () => {
  const respond = body => async () => new Response(JSON.stringify(body), { status: 200 });
  const sh = data => ({ code: 0, data: { sh600519: data } });
  const one = { symbol: '600519', market: 'sh' };
  await assert.rejects(fetchDailyBars(one, { fetchImpl: respond(sh({ qfqday: [] })), today: '2026-12-10' }), /empty_tencent_kline/);
  await assert.rejects(fetchDailyBars(one, { limit: 2, fetchImpl: respond(sh({ qfqday: rows(['2026-12-04', '2026-12-03']) })), today: '2026-12-10' }), /not_strictly_increasing/);
  await assert.rejects(fetchDailyBars(one, { limit: 2, fetchImpl: respond(sh({ qfqday: rows(['2026-12-04', '2026-12-11']) })), today: '2026-12-10' }), /future_date/);
  await assert.rejects(fetchDailyBars(one, { limit: 1, fetchImpl: respond(sh({ qfqday: [['2026-12-04', '1', '2']] })), today: '2026-12-10' }), /invalid_tencent_kline_row/);
  await assert.rejects(fetchDailyBars(one, { fetchImpl: async () => new Response('busy', { status: 503 }), today: '2026-12-10' }), /503/);
  await assert.rejects(fetchDailyBars({ symbol: '830799', market: 'bj' }, { fetchImpl: respond({}), today: '2026-12-10' }), /unsupported_market/);
});

test("today's bar counts only after the session settles (A 15:30, HK 16:30, Shanghai time)", () => {
  const bars = [{ date: '2026-12-09' }, { date: '2026-12-10' }];
  const at = iso => new Date(iso);
  assert.equal(settledBars(bars, 'sh', at('2026-12-10T07:29:00Z')).length, 1); // 15:29 Shanghai
  assert.equal(settledBars(bars, 'sh', at('2026-12-10T07:30:00Z')).length, 2); // 15:30
  assert.equal(settledBars(bars, 'hk', at('2026-12-10T08:29:00Z')).length, 1); // 16:29
  assert.equal(settledBars(bars, 'hk', at('2026-12-10T08:30:00Z')).length, 2);
  assert.equal(settledBars(bars, 'sh', at('2026-12-11T01:00:00Z')).length, 2); // next morning
});
