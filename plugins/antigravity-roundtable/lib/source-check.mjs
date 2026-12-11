// The program's own check of a researched fact (3b, approved 2026-12-11): fetch the cited page with Node's fetch and an
// honest User-Agent (no Referer, no browser disguise), read its text in the page's charset, normalize both sides and
// look for the quote. Rules come from the probe in ~/.aimeeting-room/experiments/plugin-3b-probe (72 facts, then 32 new
// ones: 92% of fetched quotes found, one checker error): edge punctuation and full/half width are not evidence; a page
// that shares no 6-character run with the quote may be script-loaded, so it is reported as "对不上", not as absent.
// Only a quote found on a page dated no later than the card's asOf makes a fact F; everything else is L with its reason.

export const UA = 'roundtable-plugin/0.1 (research data client)';
const MIN_TEXT = 200;
const TIMEOUT_MS = 25000;

const ENTITIES = { nbsp: ' ', amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", ldquo: '“', rdquo: '”', lsquo: '‘', rsquo: '’', mdash: '—', ndash: '–', hellip: '…', middot: '·', yen: '¥', emsp: ' ', ensp: ' ' };

/** The readable text of an HTML page: scripts, styles and comments dropped, block ends as line breaks, entities decoded. */
export function htmlText(html) {
  return String(html).replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<(script|style|noscript|template)\b[\s\S]*?<\/\1>/gi, ' ')
    .replace(/<(br|\/p|\/div|\/li|\/h\d|\/tr)\b[^>]*>/gi, '\n')
    .replace(/<[^>]+>/g, ' ')
    .replace(/&#x([0-9a-f]+);/gi, (_, h) => String.fromCodePoint(parseInt(h, 16)))
    .replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(Number(d)))
    .replace(/&([a-z]+);/gi, (m, n) => ENTITIES[n.toLowerCase()] ?? m);
}

/** Both sides alike: NFKC (full to half width), no markdown escapes, no whitespace, quotes dropped, dashes unified. */
export const norm = s => String(s ?? '').normalize('NFKC').replace(/\\([\\`*_{}\[\]()#+\-.!%|<>~^$=&:;,"'/?@])/g, '$1')
  .replace(/[\s​　]+/g, '').replace(/["'“”‘’「」『』《》〈〉]/g, '').replace(/[—–‐‑‒−]/g, '-').replace(/…/g, '...').toLowerCase();
/** Sentence punctuation at either end of a quote is not part of the evidence (models often close with 。); % stays. */
export const trimQuote = q => norm(q).replace(/^[。，、；：！？,.;:!?…·\-]+|[。，、；：！？,.;:!?…·\-]+$/g, '');
export function findQuote(text, quote) { const q = trimQuote(quote); return q.length > 0 && norm(text).includes(q); }

/** Whether the page shares any run of 6+ characters with the quote. */
function sharesRun(text, quote) {
  const t = norm(text), q = trimQuote(quote);
  for (let i = 0; i + 6 <= q.length; i++) if (t.includes(q.slice(i, i + 6))) return true;
  return false;
}

/** {text, finalUrl} or {reason}: GBK and GB18030 pages are decoded by their header or meta charset. */
export async function fetchText(url, fetchImpl = fetch) {
  let res;
  try {
    res = await fetchImpl(url, { headers: { 'User-Agent': UA, 'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.5' }, redirect: 'follow', signal: AbortSignal.timeout(TIMEOUT_MS) });
  } catch (e) { return { reason: `连接失败（${e.cause?.code || e.name}）` }; }
  if (!res.ok) return { reason: `HTTP ${res.status}` };
  const type = res.headers.get('content-type') || '';
  if (/pdf/i.test(type)) return { reason: 'PDF 文件暂不能核对' };
  const bytes = new Uint8Array(await res.arrayBuffer());
  const head = new TextDecoder('latin1').decode(bytes.slice(0, 4096));
  const charset = ((type.match(/charset=([\w-]+)/i) || head.match(/<meta[^>]+charset=["']?([\w-]+)/i) || [])[1] || 'utf-8').toLowerCase();
  let html;
  try { html = new TextDecoder(/gb2312|gbk|gb18030/.test(charset) ? 'gb18030' : charset).decode(bytes); } catch { html = new TextDecoder('utf-8').decode(bytes); }
  const text = htmlText(html);
  if (text.replace(/\s/g, '').length < MIN_TEXT) return { reason: '网页正文取不到（可能靠脚本加载）' };
  return { text, finalUrl: res.url || url };
}

/** found / mismatch / unmatched / unfetched / late, with the page the URL led to and the reason. */
export async function checkFact(fact, { asOf, fetch: fetchImpl = fetch }) {
  if (fact.date && asOf && fact.date > asOf) return { status: 'late', finalUrl: null, reason: `发布日期 ${fact.date} 晚于截至日 ${asOf}` };
  const page = await fetchText(fact.url, fetchImpl);
  if (!page.text) return { status: 'unfetched', finalUrl: null, reason: page.reason };
  if (findQuote(page.text, fact.quote)) return { status: 'found', finalUrl: page.finalUrl, reason: null };
  return sharesRun(page.text, fact.quote)
    ? { status: 'mismatch', finalUrl: page.finalUrl, reason: '原话与网页文字不一致（网页上有相近的文字）' }
    : { status: 'unmatched', finalUrl: page.finalUrl, reason: '网页正文里找不到相近的文字（正文可能靠脚本加载，也可能不是这一页）' };
}

/** The fact as the brief prints it (lib/brief.mjs labels: F 原文核实; L 原文未找到 / 未能核对 / 低置信, with the reason). */
export function briefFact(fact, check, id) {
  const statement = `${fact.statement}（来源：${check.finalUrl || fact.url}，${fact.date}；原话：“${fact.quote}”）`;
  if (check.status === 'found') return { id, tier: 'F', statement, sourceCheck: { status: 'VERIFIED' } };
  if (check.status === 'late') return { id, tier: 'L', statement, limitation: check.reason };
  return { id, tier: 'L', statement, sourceCheck: { status: check.status === 'unfetched' ? 'UNAVAILABLE' : 'NOT_FOUND' }, limitation: check.reason };
}
