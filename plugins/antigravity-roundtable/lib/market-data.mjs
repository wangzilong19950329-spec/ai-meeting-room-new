// Daily bars from Tencent's quote interface (ifzq.gtimg.cn), ported from the Java
// EastmoneyMarketDataService.fetchTencentKlines, and stock-code normalisation from StockMeetingDomain.
// Tencent is an unofficial interface with no published documentation; Eastmoney's daily kline drops requests that
// name this program honestly, so Tencent is the source (user decision 2026-12-10). A failed or malformed series is
// reported and the caller stops; nothing is filled in.

// Since 2026-12-10 Tencent's WAF refuses this path on web.ifzq.gtimg.cn (HTTP 501, also for a browser) while
// ifzq.gtimg.cn serves the same interface with identical bars; the user chose to switch (2026-12-10).
const TENCENT_KLINE_URL = 'https://ifzq.gtimg.cn/appstock/app/fqkline/get';
export const USER_AGENT = 'roundtable-plugin/0.1 (research data client)';
const MARKETS = new Set(['sh', 'sz', 'bj']);
const TENCENT_MARKETS = new Set(['sh', 'sz', 'hk']);

function inferMarket(symbol) {
  const first = symbol[0];
  if (first === '6' || first === '9') return 'sh';
  if (first === '0' || first === '2' || first === '3') return 'sz';
  if (first === '4' || first === '8') return 'bj';
  return null;
}

/** {symbol, market} for an A-share (6 digits, sh/sz/bj) or Hong Kong code (up to 5 digits or "9988.HK"), else null. */
export function normalizeStock(symbolText, marketText = null) {
  if (symbolText === null || symbolText === undefined) return null;
  let symbol = String(symbolText).trim();
  let market = marketText === null || marketText === undefined ? null : String(marketText).trim().toLowerCase();
  const suffixed = /^(\d{1,5})\.[hH][kK]$/.exec(symbol);
  if (suffixed) { symbol = suffixed[1]; market = 'hk'; }
  // Hong Kong codes have up to five digits and are kept zero-padded to five, like 09988.
  if (market === 'hk' || (market === null && /^\d{1,5}$/.test(symbol))) {
    if (!/^\d{1,5}$/.test(symbol)) return null;
    return { symbol: String(Number(symbol)).padStart(5, '0'), market: 'hk' };
  }
  if (!/^\d{6}$/.test(symbol)) return null;
  market = market ?? inferMarket(symbol);
  return MARKETS.has(market) ? { symbol, market } : null;
}

const shanghaiParts = now => {
  const local = new Date(now.getTime() + 8 * 3600 * 1000); // China has no daylight saving time
  return { date: local.toISOString().slice(0, 10), minutes: local.getUTCHours() * 60 + local.getUTCMinutes() };
};
const minusOneDay = date => new Date(Date.parse(date + 'T00:00:00Z') - 86400000).toISOString().slice(0, 10);

async function getJson(params, fetchImpl) {
  const url = `${TENCENT_KLINE_URL}?${new URLSearchParams(params)}`;
  const res = await fetchImpl(url, { headers: { 'User-Agent': USER_AGENT, Accept: 'application/json' }, signal: AbortSignal.timeout(20000) });
  if (!res.ok) throw new Error(`tencent_http_${res.status}`);
  return res.json();
}

function tencentBars(rows) {
  return rows.map((row, i) => {
    if (!Array.isArray(row) || row.length < 6) throw new Error(`invalid_tencent_kline_row:${i}`);
    const [date, open, close, high, low, volume] = row.map(v => (v === null || v === undefined ? null : String(v)));
    return { date, open, close, high, low, volume };
  });
}

function validate(bars, today) {
  if (!bars.length) throw new Error('canonical_daily_kline_empty:tencent');
  let previous = null;
  bars.forEach((bar, i) => {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(bar.date ?? '') || Number.isNaN(Date.parse(bar.date))) throw new Error(`canonical_daily_kline_date_invalid:tencent:${i}`);
    if (previous !== null && !(bar.date > previous)) throw new Error(`canonical_daily_kline_not_strictly_increasing:tencent:${i}`);
    if (bar.date > today) throw new Error(`canonical_daily_kline_future_date:tencent:${bar.date}`);
    previous = bar.date;
  });
}

/**
 * Daily bars, oldest first, as decimal strings. A shares come forward-adjusted ("qfq"); Tencent serves Hong Kong
 * only unadjusted, which the source name and `adjusted: false` say. Tencent caps a request (about 640 A-share bars),
 * so a longer window is filled with earlier pages ending the day before the earliest bar so far.
 * @returns {Promise<{bars: object[], adjusted: boolean, source: string, pages: number}>}
 */
export async function fetchDailyBars({ symbol, market }, { limit = 1300, fetchImpl = fetch, today = shanghaiParts(new Date()).date } = {}) {
  if (!TENCENT_MARKETS.has(market)) throw new Error(`tencent_history_unsupported_market:${market}`);
  const instrument = market + symbol;
  let series = 'qfqday';
  const root = await getJson({ param: `${instrument},day,,,${Math.max(30, limit)},qfq` }, fetchImpl);
  const data = root?.data?.[instrument];
  let rows = data?.[series];
  let adjusted = true;
  if ((!Array.isArray(rows) || !rows.length) && Array.isArray(data?.day) && data.day.length) {
    // Tencent serves Hong Kong stocks only unadjusted, under "day", even when adjustment is requested.
    rows = data.day; adjusted = false; series = 'day';
  }
  if (!Array.isArray(rows) || !rows.length) throw new Error(`empty_tencent_kline:${instrument}:${series}`);
  const bars = tencentBars(rows);
  let pages = 1;
  const maxPages = Math.floor(limit / 600) + 2;
  while (bars.length < limit && pages < maxPages) {
    const earliest = bars[0].date;
    const page = await getJson({ param: `${instrument},day,,${minusOneDay(earliest)},${Math.max(30, limit - bars.length)},qfq` }, fetchImpl);
    const pageRows = page?.data?.[instrument]?.[series];
    pages++;
    if (!Array.isArray(pageRows) || !pageRows.length) break;
    const older = tencentBars(pageRows).filter(bar => bar.date < earliest);
    if (!older.length) break;
    bars.unshift(...older);
  }
  validate(bars, today);
  return { bars, adjusted, source: adjusted ? '腾讯证券' : '腾讯证券（不复权）', pages };
}

/**
 * The series as of the last settled close: during trading the provider already lists today's bar at the latest
 * price, which must count neither as a finished day nor as a close (A shares settle at 15:30, Hong Kong at 16:30).
 */
export function settledBars(bars, market, now = new Date()) {
  const { date, minutes } = shanghaiParts(now);
  const settled = market === 'hk' ? 16 * 60 + 30 : 15 * 60 + 30;
  if (bars.length && minutes < settled && bars[bars.length - 1].date === date) return bars.slice(0, -1);
  return bars;
}
