// The five-interval return question for a daily price series and its reference class, ported line for line from
// the Java PriceSeriesOutcome (question, rollingDistribution, historyBinsText, returnPct) and
// RoundtableV2OutcomeJudge.bin. Parity with Java is tested to the last digit; two Java behaviours matter for that:
// DoubleStream.sum()/average() use compensated (Kahan) summation, and BigDecimal.valueOf(double) rounds the
// double's shortest decimal form.
import { parse, fromDouble, divide, subtract, setScale, toPlainString, toNumber, ONE } from './decimal.mjs';

/** Volatility for the outcome intervals comes from the most recent year of daily returns. */
export const VOLATILITY_WINDOW = 250;

/** java.util.stream.DoubleStream.sum(): Kahan summation with the simple sum kept for the infinite case. */
export function javaSum(values) {
  let sum = 0, compensation = 0, simple = 0;
  for (const value of values) {
    const tmp = value - compensation;
    const velvel = sum + tmp;
    compensation = (velvel - sum) - tmp;
    sum = velvel;
    simple += value;
  }
  const result = sum - compensation;
  return Number.isNaN(result) && !Number.isFinite(simple) ? simple : result;
}

/** DoubleStream.average().orElse(0). */
export const javaAverage = values => (values.length ? javaSum(values) / values.length : 0);

/** Historical and realized returns share the same precision before applying interval bounds. */
export function returnPct(baseClose, endClose) {
  return toNumber(subtract(divide(endClose, baseClose, 10), ONE)) * 100;
}

/** The interval a return falls in: the middle interval holds both bounds, outer ones hold the bound nearer zero. */
export function bin(options, change) {
  for (let i = 0; i < options.length; i++) {
    const { lowerPct: lower, upperPct: upper } = options[i];
    let inside;
    if (lower === null) inside = change < upper;
    else if (upper === null) inside = change > lower;
    else if (lower < 0 && upper > 0) inside = change >= lower && change <= upper;
    else if (upper <= 0) inside = change >= lower && change < upper;
    else inside = change > lower && change <= upper;
    if (inside) return i;
  }
  throw new Error(`return ${change}% matches no outcome interval`);
}

const option = (id, label, lowerPct, upperPct) => ({ id, label, lowerPct, upperPct });
const pct = ratio => toPlainString(setScale(fromDouble(ratio * 100), 2)) + '%';

/**
 * Five return intervals cut symmetrically at ±0.5σ and ±1.5σ, where σ is the recent daily volatility scaled to the
 * horizon, and the share of every rolling horizon-day return of the sample in each interval.
 * @param {{u: bigint, s: number}[]} closes positive closes, oldest first
 */
export function question(closes, horizon, firstDate, baseDate, title) {
  const daily = [];
  for (let i = closes.length - VOLATILITY_WINDOW; i < closes.length; i++) daily.push(toNumber(closes[i]) / toNumber(closes[i - 1]) - 1);
  const mean = javaAverage(daily);
  const variance = javaSum(daily.map(value => (value - mean) * (value - mean))) / (daily.length - 1);
  const sigmaPct = Math.sqrt(variance) * Math.sqrt(horizon) * 100;
  const inner = Math.max(1, Math.round(0.5 * sigmaPct));
  const outer = Math.max(inner + 1, Math.round(1.5 * sigmaPct));
  const options = [
    option('A', `跌幅超过${outer}%`, null, -outer),
    option('B', `下跌${inner}%–${outer}%`, -outer, -inner),
    option('C', `在±${inner}%以内`, -inner, inner),
    option('D', `上涨${inner}%–${outer}%`, inner, outer),
    option('E', `涨幅超过${outer}%`, outer, null),
  ];
  const sampleCount = closes.length - horizon;
  const counts = options.map(() => 0);
  for (let i = 0; i < sampleCount; i++) counts[bin(options, returnPct(closes[i], closes[i + horizon]))]++;
  const historyBins = {};
  options.forEach((o, i) => { historyBins[o.id] = counts[i] / sampleCount; });
  return {
    id: 'OUTCOME', kind: 'PROBABILITY', title, horizonTradingDays: horizon,
    // The starting point for judging the outcome at expiry: the latest close actually available.
    baseDate, baseClose: toNumber(closes[closes.length - 1]),
    sigmaPct: toNumber(setScale(fromDouble(sigmaPct), 2)),
    options, historyBins, historySampleCount: sampleCount, historyStartDate: firstDate, historyEndDate: baseDate,
  };
}

/** Reference class: the distribution of every rolling horizon-day return in the sample, as fact text. */
export function rollingDistribution(closes, horizon) {
  const returns = [];
  for (let i = 0; i + horizon < closes.length; i++) returns.push(toNumber(closes[i + horizon]) / toNumber(closes[i]) - 1);
  returns.sort((a, b) => a - b);
  const percentile = p => returns[Math.max(0, Math.min(returns.length - 1, Math.ceil(p * returns.length) - 1))];
  const up = returns.filter(value => value > 0).length;
  return `P10 ${pct(percentile(0.10))}，P25 ${pct(percentile(0.25))}，P50 ${pct(percentile(0.50))}，P75 ${pct(percentile(0.75))}`
    + `，P90 ${pct(percentile(0.90))}，上涨占比 ${pct(up / returns.length)}`;
}

/** The question's interval shares as fact text, with how thin the sample is (rolling windows overlap). */
export function historyBinsText(q) {
  const parts = q.options.map(o => `${o.id}（${o.label}）${pct(q.historyBins[o.id])}`);
  const windows = q.historySampleCount, horizon = q.horizonTradingDays;
  const independent = Math.floor((windows + horizon - 1) / horizon);
  return `按结果题五档：${parts.join('，')}；滚动窗口共${windows}个，按互不重叠计为${independent}段`;
}

export { parse };
