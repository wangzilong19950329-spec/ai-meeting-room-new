// Preloaded with `node --import` into a server under test: replaces fetch with a fake Tencent daily-kline service,
// so a meeting can be opened without the network. Configured by environment variables:
//   FAKE_TENCENT_BARS  number of trading days the fake has (default 1400), ending FAKE_TENCENT_END (default 2026-12-04)
//   FAKE_TENCENT_MODE  "ok" (default) or "http503"
// A-share instruments are served under qfqday, Hong Kong under day, at most 640 bars per request ending at the
// requested date, like the real service. Like the real service since 2026-12-10, only ifzq.gtimg.cn answers; the
// fqkline path on web.ifzq.gtimg.cn gets Tencent's WAF refusal (HTTP 501).
const count = Number(process.env.FAKE_TENCENT_BARS || 1400);
const end = process.env.FAKE_TENCENT_END || '2026-12-04';
const mode = process.env.FAKE_TENCENT_MODE || 'ok';

export function fakeDates(n = count, last = end) {
  const out = [], d = new Date(last + 'T00:00:00Z');
  while (out.length < n) { if (d.getUTCDay() % 6) out.unshift(d.toISOString().slice(0, 10)); d.setUTCDate(d.getUTCDate() - 1); }
  return out;
}

/** A deterministic, bumpy price path: [date, close, high] rows as Tencent strings. */
export function fakeRows(dates) {
  let price = 50;
  return dates.map((date, i) => {
    price *= 1 + 0.018 * Math.sin(i * 1.7) + 0.009 * Math.sin(i * 0.31);
    return [date, price.toFixed(2), price.toFixed(2), (price * 1.01).toFixed(2), (price * 0.99).toFixed(2), '1000'];
  });
}

const all = fakeRows(fakeDates());
// FAKE_WEB: a JSON file {url: {status, type, body}} of pages members cite during research (3b); any other non-Tencent
// URL answers 404.
const web = process.env.FAKE_WEB ? JSON.parse((await import('node:fs')).readFileSync(process.env.FAKE_WEB, 'utf8')) : null;
globalThis.fetch = async url => {
  if (web && !String(url).includes('gtimg.cn')) {
    const p = web[String(url)];
    return p ? new Response(p.body, { status: p.status ?? 200, headers: { 'content-type': p.type ?? 'text/html; charset=utf-8' } }) : new Response('not found', { status: 404 });
  }
  if (mode === 'http503') return new Response('busy', { status: 503 });
  const u = new URL(url);
  if (u.host !== 'ifzq.gtimg.cn') return new Response('<html>waf 501</html>', { status: 501 });
  const param = u.searchParams.get('param');
  const [instrument, , , upto, n] = param.split(',');
  const rows = (upto ? all.filter(r => r[0] <= upto) : all).slice(-Math.min(Number(n), 640));
  const series = instrument.startsWith('hk') ? 'day' : 'qfqday';
  return new Response(JSON.stringify({ code: 0, data: { [instrument]: { [series]: rows } } }), { status: 200 });
};
