import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2View } from './roundtableV2View.mjs'
import { renderComponent } from './challenge.fixture.mjs'

const { legacy } = JSON.parse(readFileSync(new URL(
  '../../../../../src/test/resources/fixtures/evidence-caliber-audit-103.json', import.meta.url), 'utf8'))
const cloud104 = JSON.parse(readFileSync(new URL(
  '../../../../../src/test/resources/fixtures/evidence-review-cloud-104.json', import.meta.url), 'utf8'))

test('legacy facts without caliber retain their values, sources and reasons in the view', () => {
  const before = structuredClone(legacy)
  const view = buildRoundtableV2View(legacy)

  assert.deepEqual(view.factCounts, { F: 1, L: 1, G: 1 })
  assert.equal(view.facts[0].text, '9月季度回购金额2.21亿美元')
  assert.equal(view.facts[0].sourceUrl, 'http://127.0.0.1/legacy/buyback')
  assert.equal(view.facts[0].periodText, '期次 2026-07-01至2026-09-30')
  assert.equal(view.facts[1].note, '只有一侧取得原文')
  assert.equal(view.facts[2].note, '未找到分部单独披露')
  assert.deepEqual(legacy, before)
})

test('the real Vue fact panel renders old facts without caliber fields', async () => {
  const view = buildRoundtableV2View(legacy)
  const html = await renderComponent('RoundtableV2Result', { view, embedded: true, parts: ['facts'] })

  assert.match(html, /9月季度回购金额2\.21亿美元/)
  assert.match(html, /现金流量表回购支出18\.36亿元人民币/)
  assert.match(html, /只有一侧取得原文/)
  assert.match(html, /未找到分部单独披露/)
  assert.match(html, /href="http:\/\/127\.0\.0\.1\/legacy\/buyback"/)
  assert.doesNotMatch(html, /undefined|NaN|\[object Object\]/)
})

test('meeting 104 shaped records preserve concrete dates and textual caliber on reload', () => {
  const before = structuredClone(cloud104)
  const view = buildRoundtableV2View(cloud104)

  assert.deepEqual(view.factCounts, { F: 0, L: 1, G: 1 })
  assert.equal(view.facts[0].text, '云智能集团最新财务季度收入同比增长53%')
  assert.equal(view.facts[0].periodText, '期次 2026-07-01至2026-09-30')
  assert.equal(view.facts[0].sourceUrl, 'http://127.0.0.1/legacy/cloud-104')
  assert.equal(view.facts[0].note, '旧记录：双方引文通过，但期间口径未通过程序比较')
  assert.equal(view.facts[1].note, '口径不符：期间标签与具体季度日期不一致')
  assert.deepEqual(cloud104, before)
})

test('the real Vue fact panel still renders meeting 104 shaped cloud records', async () => {
  const html = await renderComponent('RoundtableV2Result', {
    view: buildRoundtableV2View(cloud104), embedded: true, parts: ['facts'],
  })

  assert.match(html, /云智能集团最新财务季度收入同比增长53%/)
  assert.match(html, /2026-07-01至2026-09-30/)
  assert.match(html, /旧记录：双方引文通过，但期间口径未通过程序比较/)
  assert.match(html, /口径不符：期间标签与具体季度日期不一致/)
  assert.match(html, /href="http:\/\/127\.0\.0\.1\/legacy\/cloud-104"/)
  assert.doesNotMatch(html, /undefined|NaN|\[object Object\]/)
})
