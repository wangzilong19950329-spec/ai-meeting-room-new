// The research stage (3b, approved 2026-12-11): each member searches privately from its own perspective and submits up
// to 8 facts with the page it read, a verbatim quote and the page's date; lib/source-check.mjs checks each one. The brief
// is the probe's (~/.aimeeting-room/experiments/plugin-3b-probe/research.mjs), whose second version kept the page's
// script and punctuation (no Traditional/Simplified conversion) and found 92% of fetched quotes verbatim. Antigravity
// agents have search_web but no page reader (2026-12-12): members copy quotes from the page text the search returns,
// and the program opens the page to check them; asked to open pages, Hydrogen searched until the time limit.
export const MAX_FACTS = 8;
export const NOTHING_FOUND = '没有找到可用的事实';

/** The research brief: who the member is, the card, the shared market facts not to repeat, and the rules. */
export function researchBrief({ system, card, sharedFacts }) {
  return `${system.split('\n')[0]}\n\n现在是会前调研。议题：${card.topic}；展望期：${card.horizon}；截至：${card.asOf}。\n`
    + `下面这些行情事实三位议员都已经有了，不要重复它们：\n${sharedFacts}\n\n`
    + `请按你的分析视角上网调研，找出对这个议题最有用的事实，最多 ${MAX_FACTS} 条。你找到的事实只有你自己看得到，程序会去打开你给的网页核对原话。规则：\n`
    + `1. 用 search_web 搜索；原话从搜索结果给出的网页原文里逐字复制，不要用搜索工具自己写的概括句；网址写那条结果对应的链接。程序会打开网页核对原话。\n`
    + `2. 原话 20–120 字，必须原样照抄网页上的连续文字，包含关键数字或判断，不要改写、不要省略中间的字。\n`
    + `3. 只用发布日期不晚于 ${card.asOf} 的网页；发布日期写网页上标明的日期，格式 YYYY-MM-DD。\n`
    + `4. 不要用这只股票的行情数字（上面已有），找基本面、行业、政策、资金、公司事件等。\n`
    + `5. 原话按网页原样照抄：网页是繁体就写繁体，是简体就写简体，不要转换；标点也照抄，不要自己加句号。\n`
    + `只按下面的格式作答，不要别的文字（一条也没找到时只写：${NOTHING_FOUND}）：\n`
    + `【事实 1】\n陈述：……（一句话，你从原话得出的事实）\n网址：https://……\n原话：……\n发布日期：YYYY-MM-DD\n【事实 2】……（依此类推）`;
}

const validDate = d => { const [y, m, day] = d.split('-').map(Number), t = new Date(Date.UTC(y, m - 1, day)); return t.getUTCFullYear() === y && t.getUTCMonth() === m - 1 && t.getUTCDate() === day; };

/** {facts: [{statement, url, quote, date}], error}: every field present, a web address, a real date, at most 8. */
export function parseResearch(text) {
  const blocks = String(text ?? '').replace(/\r\n?/g, '\n').split(/(?=【事实\s*\d+】)/).filter(b => /^【事实/.test(b));
  if (!blocks.length) return String(text ?? '').includes(NOTHING_FOUND) ? { facts: [], error: null }
    : { facts: [], error: `没有读到【事实 1】这样的条目；一条也没找到时只写“${NOTHING_FOUND}”` };
  const errors = [], facts = [];
  if (blocks.length > MAX_FACTS) errors.push(`最多 ${MAX_FACTS} 条事实，现在 ${blocks.length} 条`);
  blocks.forEach((b, i) => {
    const n = Number(b.match(/^【事实\s*(\d+)】/)[1]), subject = `事实 ${n}`;
    if (n !== i + 1) errors.push(`${subject} 编号须从 1 连续`);
    const get = name => (b.match(new RegExp(`(?:^|\\n)\\s*${name}[：:][ \\t]*([^\\n]*)`)) || [])[1]?.trim() || null;
    const fact = { statement: get('陈述'), url: get('网址'), quote: get('原话'), date: get('发布日期') };
    for (const [name, key] of [['陈述', 'statement'], ['网址', 'url'], ['原话', 'quote'], ['发布日期', 'date']]) if (!fact[key]) errors.push(`${subject} 缺少“${name}：”`);
    if (fact.url && !/^https?:\/\/\S+$/.test(fact.url)) errors.push(`${subject} 的网址要以 http:// 或 https:// 开头`);
    if (fact.date && !(/^\d{4}-\d{2}-\d{2}$/.test(fact.date) && validDate(fact.date))) errors.push(`${subject} 的发布日期要写成 YYYY-MM-DD`);
    if (fact.quote && fact.quote.replace(/\s/g, '').length < 8) errors.push(`${subject} 的原话太短，要照抄网页上一段包含关键数字或判断的原文`);
    facts.push(fact);
  });
  return { facts, error: errors.length ? errors.join('；') : null };
}
