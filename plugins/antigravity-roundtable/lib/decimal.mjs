// Exact decimal arithmetic on BigInt for the few java.math.BigDecimal operations the price code uses, so prices,
// returns and rounded figures come out digit for digit as in Java. A value is {u: BigInt unscaled, s: scale >= 0},
// meaning u / 10^s. Rounding is HALF_UP (ties away from zero), Java's RoundingMode.HALF_UP.

const TEN = 10n;
const pow10 = n => TEN ** BigInt(n);
const abs = x => (x < 0n ? -x : x);

/** Parses "123", "-0.0450", "1.5e-7" or "2E+3". Returns null for anything else. */
export function parse(text) {
  const m = /^([+-]?)(\d*)(?:\.(\d*))?(?:[eE]([+-]?\d+))?$/.exec(String(text ?? '').trim());
  if (!m || (m[2] === '' && (m[3] ?? '') === '')) return null;
  const frac = m[3] ?? '';
  let u = BigInt((m[2] || '0') + frac), s = frac.length - Number(m[4] ?? 0);
  if (m[1] === '-') u = -u;
  if (s < 0) { u *= pow10(-s); s = 0; }
  return { u, s };
}

/** Java BigDecimal.valueOf(double): the shortest decimal that reads back as the same double. */
export function fromDouble(x) {
  if (!Number.isFinite(x)) throw new Error(`not a finite number: ${x}`);
  return parse(String(x));
}

export const ONE = { u: 1n, s: 0 };
export const fromInt = n => ({ u: BigInt(n), s: 0 });

function align(a, b) {
  const s = Math.max(a.s, b.s);
  return [a.u * pow10(s - a.s), b.u * pow10(s - b.s), s];
}
export const add = (a, b) => { const [x, y, s] = align(a, b); return { u: x + y, s }; };
export const subtract = (a, b) => { const [x, y, s] = align(a, b); return { u: x - y, s }; };
export const multiply = (a, b) => ({ u: a.u * b.u, s: a.s + b.s });
export const compare = (a, b) => { const [x, y] = align(a, b); return x < y ? -1 : x > y ? 1 : 0; };
export const signum = a => (a.u < 0n ? -1 : a.u > 0n ? 1 : 0);

/** n / d rounded HALF_UP to an integer. */
function roundDiv(n, d) {
  const negative = (n < 0n) !== (d < 0n);
  const an = abs(n), ad = abs(d);
  let q = an / ad;
  if ((an % ad) * 2n >= ad) q += 1n;
  return negative ? -q : q;
}

/** a / b with `scale` decimals, HALF_UP (BigDecimal.divide(b, scale, HALF_UP)). */
export function divide(a, b, scale) {
  if (b.u === 0n) throw new Error('division by zero');
  return { u: roundDiv(a.u * pow10(b.s + scale), b.u * pow10(a.s)), s: scale };
}

/** BigDecimal.setScale(scale, HALF_UP). */
export function setScale(a, scale) {
  if (scale >= a.s) return { u: a.u * pow10(scale - a.s), s: scale };
  return { u: roundDiv(a.u, pow10(a.s - scale)), s: scale };
}

/** BigDecimal.toPlainString(). */
export function toPlainString(a) {
  const digits = abs(a.u).toString().padStart(a.s + 1, '0');
  const int = digits.slice(0, digits.length - a.s), frac = digits.slice(digits.length - a.s);
  return (a.u < 0n ? '-' : '') + int + (a.s ? '.' + frac : '');
}

/** BigDecimal.doubleValue(): the double nearest to the exact value. */
export const toNumber = a => Number(toPlainString(a));
