// The program checks each researched fact against its page itself (3b, approved 2026-12-11): it fetches the page with
// Node's own fetch and an honest User-Agent, reads the text in the page's charset, normalizes both sides and looks for
// the quote. Found and dated no later than the card's asOf → F (原文核实); otherwise L with the reason. Rules measured
// in ~/.aimeeting-room/experiments/plugin-3b-probe (72 + 32 facts): edge punctuation and full/half width are not part of
// the evidence; a page with no 6+ character run in common may be script-loaded, so it is "对不上", not "原话不在".
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { htmlText, findQuote, checkFact, briefFact, UA } from '../lib/source-check.mjs';

const page = (body, { status = 200, type = 'text/html; charset=utf-8', url } = {}) => {
  const res = new Response(body, { status, headers: { 'content-type': type } });
  if (url) Object.defineProperty(res, 'url', { value: url });
  return res;
};
const ARTICLE = '<html><head><title>t</title><style>p{}</style><script>var hidden = "下调至6%";</script></head><body>'
  + '<p>据悉，美银证券于12月8日发布报告称，H股目标价由630港元下调至330港元，A股目标价由487元下调至240元，'
  + '报告同时将2026/27/28年盈利预测分别下调6%/16%/20%，对应每股盈利预测下调。</p>'
  + '<p>该行认为“储能&nbsp;价格竞争”仍将持续&mdash;至少到明年上半年。</p>'.repeat(3)
  + '<p>（正文其余部分：行业排产、出口退税调整、海外工厂进展、季度毛利率走势与机构持仓变化等段落。）</p>'.repeat(3) + '</body></html>';

test('page text: scripts and styles dropped, entities decoded', () => {
  const t = htmlText(ARTICLE);
  assert.ok(!t.includes('var hidden'));
  assert.ok(t.includes('“储能 价格竞争”仍将持续—至少'));
});

test('a quote is found despite width, spacing, quotes and edge punctuation, but not with a digit changed', () => {
  const t = htmlText(ARTICLE);
  assert.ok(findQuote(t, 'H股目标价由630港元下调至330港元，A股目标价由487元下调至240元。'), 'closing 。 where the page has ，');
  assert.ok(findQuote(t, 'Ｈ股目标价由６３０港元下调至３３０港元'), 'full-width digits and letters');
  assert.ok(findQuote(t, '"储能 价格竞争"仍将持续-至少到明年上半年'), 'straight quotes and a hyphen for curly quotes and a dash');
  assert.ok(findQuote(t, '盈利预测分别下调6%\\/16%\\/20%'), 'markdown escapes');
  assert.ok(!findQuote(t, 'H股目标价由630港元下调至331港元'), 'a changed digit is not found');
  assert.ok(!findQuote(t, '。，'), 'punctuation alone is not a quote');
});

const fact = over => ({ statement: '美银下调宁德时代目标价', url: 'https://news.example.cn/a/1.html', quote: 'H股目标价由630港元下调至330港元', date: '2026-12-08', ...over });
const fetcher = res => async (url, init) => { assert.equal(init.headers['User-Agent'], UA, 'honest User-Agent'); assert.ok(!('Referer' in init.headers)); return typeof res === 'function' ? res(url) : res; };

test('found and not later than asOf: F, with the page the redirect led to', async () => {
  const c = await checkFact(fact(), { asOf: '2026-12-11', fetch: fetcher(page(ARTICLE, { url: 'https://finance.example.cn/a/1.html' })) });
  assert.deepEqual([c.status, c.finalUrl], ['found', 'https://finance.example.cn/a/1.html']);
  const b = briefFact(fact(), c, 'F-11');
  assert.deepEqual([b.id, b.tier, b.sourceCheck.status], ['F-11', 'F', 'VERIFIED']);
  assert.match(b.statement, /美银下调宁德时代目标价/);
  assert.match(b.statement, /finance\.example\.cn/);
});

test('every other outcome is L with the reason', async () => {
  const asOf = '2026-12-11';
  const cases = [
    [fact({ quote: 'H股目标价由630港元下调至350港元' }), page(ARTICLE), 'mismatch', 'NOT_FOUND', /不一致/],
    [fact({ quote: '公司前三季度营业收入同比增长百分之十二' }), page(ARTICLE), 'unmatched', 'NOT_FOUND', /找不到相近的文字/],
    [fact(), page('forbidden', { status: 403 }), 'unfetched', 'UNAVAILABLE', /403/],
    [fact(), page('%PDF-1.7', { type: 'application/pdf' }), 'unfetched', 'UNAVAILABLE', /PDF/],
    [fact(), page('<html><body><div id="app">加载中</div></body></html>'), 'unfetched', 'UNAVAILABLE', /正文/],
    [fact({ date: '2026-12-12' }), page(ARTICLE), 'late', null, /晚于/],
  ];
  for (const [f, res, status, check, why] of cases) {
    const c = await checkFact(f, { asOf, fetch: fetcher(res) });
    assert.equal(c.status, status, f.quote + ' ' + status);
    const b = briefFact(f, c, 'L-1');
    assert.equal(b.tier, 'L');
    assert.equal(b.sourceCheck?.status ?? null, check);
    assert.match(b.limitation, why);
  }
  const down = await checkFact(fact(), { asOf, fetch: async () => { throw Object.assign(new Error('fetch failed'), { cause: { code: 'ECONNRESET' } }); } });
  assert.equal(down.status, 'unfetched');
});

test('a GBK page is read in its own charset', async () => {
  // "贵州茅台营业收入同比增长" in GBK, repeated past the minimum text length.
  const gbk = Buffer.from('b9f3d6ddc3a9cca8d3aad2b5cad5c8ebcdacb1c8d4f6b3a4', 'hex');
  const body = Buffer.concat([Buffer.from('<html><head><meta charset="gbk"></head><body><p>'), ...Array(20).fill(gbk), Buffer.from('</p></body></html>')]);
  const c = await checkFact(fact({ quote: '贵州茅台营业收入同比增长' }), { asOf: '2026-12-11', fetch: fetcher(page(body, { type: 'text/html' })) });
  assert.equal(c.status, 'found');
});
