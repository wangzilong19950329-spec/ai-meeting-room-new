// Facts and the outcome question computed from a stock's daily bars, ported from the Java StockMeetingDomain:
// the history-length gate and title, the reference-class fact, and the price facts of its Hong Kong path
// (close, 1/5/20/60-day returns, drawdown from the 60-day high, deviation from MA20/MA60, 20-day volatility),
// which the plugin uses for every market. Figures are shown with two decimals as Java shows them.
import { parse, divide, subtract, multiply, add as plus, setScale, toPlainString, toNumber, compare, signum, fromDouble, fromInt, ONE } from './decimal.mjs';
import { question, rollingDistribution, historyBinsText, javaAverage, VOLATILITY_WINDOW } from './price-outcome.mjs';

const HUNDRED = fromInt(100);
const day = date => (date && date.length > 10 ? date.slice(0, 10) : date);

function percentChange(now, base) {
  return setScale(multiply(subtract(divide(now, base, 8), ONE), HUNDRED), 2);
}

function addFact(facts, label, value, unit, period, source) {
  if (value === null || value === undefined || period === null || period === undefined) return;
  const shown = toPlainString(setScale(value, 2));
  facts.push({ tier: 'F', question: label, statement: `${label}：${shown}${unit}`, value: shown, unit, period, source, singleSource: true });
}

function addReturn(facts, label, closes, periods, asOf, source) {
  if (closes.length <= periods) return;
  const base = closes[closes.length - 1 - periods];
  if (signum(base) === 0) return;
  addFact(facts, label, percentChange(closes[closes.length - 1], base), '%', asOf, source);
}

/** Price facts from the bars; `currency` labels the close (港元, 元). */
export function barFacts(bars, { source, adjusted, currency }) {
  const facts = [], closes = [], highs = [];
  let asOf = null;
  for (const bar of bars) {
    const close = parse(bar.close);
    if (!close || signum(close) <= 0) continue;
    closes.push(close);
    highs.push(parse(bar.high));
    asOf = day(bar.date);
  }
  if (!closes.length) return facts;
  const close = closes[closes.length - 1];
  const kind = adjusted ? '前复权' : '不复权';
  addFact(facts, `收盘价（${asOf}，${kind}日K${adjusted ? '' : '，未计分红'}）`, close, currency, asOf, source);
  addReturn(facts, `当日涨跌幅（${asOf}，程序按日K计算）`, closes, 1, asOf, source);
  addReturn(facts, `近5个交易日涨跌幅（截至 ${asOf}，程序按日K计算）`, closes, 5, asOf, source);
  addReturn(facts, `近20个交易日涨跌幅（截至 ${asOf}，程序按日K计算）`, closes, 20, asOf, source);
  addReturn(facts, `近60个交易日涨跌幅（截至 ${asOf}，程序按日K计算）`, closes, 60, asOf, source);
  if (highs.length >= 60) {
    let high = null;
    for (const h of highs.slice(-60)) if (h && (high === null || compare(h, high) > 0)) high = h;
    if (high && signum(high) > 0) addFact(facts, `距近60个交易日最高价回撤（截至 ${asOf}，程序计算）`, percentChange(close, high), '%', asOf, source);
  }
  for (const window of [20, 60]) {
    if (closes.length < window) continue;
    const sum = closes.slice(-window).reduce(plus, fromInt(0));
    const average = divide(sum, fromInt(window), 8);
    addFact(facts, `收盘价相对MA${window}偏离（${asOf}，程序计算）`, percentChange(close, average), '%', asOf, source);
  }
  if (closes.length > 20) {
    const logs = [];
    for (let i = closes.length - 20; i < closes.length; i++) logs.push(Math.log(toNumber(closes[i]) / toNumber(closes[i - 1])));
    const mean = javaAverage(logs);
    const variance = javaAverage(logs.map(value => (value - mean) * (value - mean)));
    addFact(facts, `20日历史波动率（年化，${asOf}，程序计算）`, fromDouble(Math.sqrt(variance) * Math.sqrt(252) * 100), '%', asOf, source);
  }
  return facts;
}

function referenceFact(closes, horizon, { source, adjusted }, q) {
  // "本股" twice and the vendor only as the channel, as in Java: "程序按腾讯不复权日K计算" was read by all three members
  // of meeting 20261211-090939-hk09988 as Tencent Holdings' history.
  const label = `历史参照（本股近${closes.length}个交易日，滚动${horizon}个交易日涨跌幅，程序按本股${adjusted ? '前复权' : '不复权'}日K计算`
    + `${adjusted ? '' : '，未计分红'}，日K取自${source.startsWith('腾讯证券') ? '腾讯证券' : '东方财富'}行情接口）`;
  return { tier: 'F', question: label, statement: `${label}：${rollingDistribution(closes, horizon)}；${historyBinsText(q)}`,
    source, singleSource: true, referenceClass: true };
}

/**
 * The outcome question, its reference-class fact and the price facts for one series.
 * @param {{bars: {date: string, close: string, high: string|null}[], horizon: number, source: string,
 *   adjusted: boolean, currency: string}} input bars oldest first, prices as decimal strings
 * @returns {{question?: object, referenceFact?: object, gap?: string, barFacts: object[]}}
 */
export function buildPriceOutcome({ bars, horizon, source, adjusted, currency }) {
  const closes = [];
  let firstDate = null, baseDate = null;
  for (const bar of bars) {
    const close = parse(bar.close);
    if (!close || signum(close) <= 0) continue;
    closes.push(close);
    if (firstDate === null) firstDate = bar.date;
    baseDate = bar.date;
  }
  const result = {};
  if (horizon <= 0 || closes.length < horizon + VOLATILITY_WINDOW + 1) {
    result.gap = `HISTORY_TOO_SHORT: ${closes.length} bars`;
  } else {
    const title = `未来${horizon}个交易日收益率（以${baseDate}收盘价为起点，${adjusted ? '前复权）' : '不复权，未计分红）'}`;
    result.question = question(closes, horizon, firstDate, baseDate, title);
    result.referenceFact = referenceFact(closes, horizon, { source, adjusted }, result.question);
  }
  result.barFacts = barFacts(bars, { source, adjusted, currency });
  return result;
}
