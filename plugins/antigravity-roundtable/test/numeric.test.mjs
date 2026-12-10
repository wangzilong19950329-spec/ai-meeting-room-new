// The numeric primitives under the price port, against Java's own answers: DoubleStream sum/average (compensated
// summation), BigDecimal.valueOf(double).setScale(2, HALF_UP), BigDecimal divide with HALF_UP, and setScale ties.
// These rarely change a two-decimal figure, so the series cases alone cannot tell them from simpler code.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { javaSum, javaAverage } from '../lib/price-outcome.mjs';
import { parse, fromDouble, divide, setScale, toPlainString } from '../lib/decimal.mjs';

const { input, expected } = JSON.parse(readFileSync(join(new URL('.', import.meta.url).pathname, 'fixtures/numeric-cases.json'), 'utf8'));
const same = (actual, javaText) => Object.is(actual, Number(javaText));

test('DoubleStream sum and average', () => {
  input.sums.forEach((values, i) => {
    const doubles = values.map(Number);
    assert.ok(same(javaSum(doubles), expected.sums[i].sum), `sum ${i}: ${javaSum(doubles)} vs ${expected.sums[i].sum}`);
    assert.ok(same(javaAverage(doubles), expected.sums[i].average), `average ${i}: ${javaAverage(doubles)} vs ${expected.sums[i].average}`);
  });
});

test('BigDecimal.valueOf(double).setScale(2, HALF_UP)', () => {
  assert.deepEqual(input.valueOfScale2.map(x => toPlainString(setScale(fromDouble(Number(x)), 2))), expected.valueOfScale2);
});

test('BigDecimal.divide(b, scale, HALF_UP)', () => {
  assert.deepEqual(input.divides.map(([a, b, scale]) => toPlainString(divide(parse(a), parse(b), scale))), expected.divides);
});

test('BigDecimal.setScale(2, HALF_UP)', () => {
  assert.deepEqual(input.setScale2.map(x => toPlainString(setScale(parse(x), 2))), expected.setScale2);
});
