import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2View } from './roundtableV2View.mjs'
import { buildRoundtableV2Live } from './liveView.mjs'
import { renderComponent } from './challenge.fixture.mjs'

const legacy = JSON.parse(readFileSync(new URL(
  '../../../../../src/test/resources/fixtures/research-legacy-c4.json', import.meta.url), 'utf8'))

test('old reused, leads and independentOf research lines retain their historical meaning', () => {
  const before = structuredClone(legacy)
  const view = buildRoundtableV2View(legacy)

  assert.equal(view.research.length, 1)
  assert.equal(view.research[0].summaryText, '问了 3 题：复用已有资料 1 题，低置信线索 1 题，新查 1 题')
  assert.deepEqual(view.research[0].questions, [
    { question: '去年营收总额是多少？', sourceText: '复用 F-1' },
    { question: '最新订单规模是多少？', sourceText: '低置信线索 L-1（未核原文）' },
    { question: '最新订单规模是多少？', sourceText: '独立复搜 → F-2（线索 L-1）' },
  ])
  assert.deepEqual(legacy, before)
})

test('the real Vue meeting process still renders historical reuse and lead lines', async () => {
  const html = await renderComponent('RoundtableV2Result', {
    view: buildRoundtableV2View(legacy), embedded: true, parts: ['main'],
  })

  assert.match(html, /去年营收总额是多少？/)
  assert.match(html, /最新订单规模是多少？/)
  assert.match(html, /复用 F-1/)
  assert.match(html, /低置信线索 L-1（未核原文）/)
  assert.match(html, /独立复搜 → F-2（线索 L-1）/)
  assert.doesNotMatch(html, /undefined|NaN|\[object Object\]/)
})

test('the live timeline keeps old research tags and fact references', () => {
  const live = buildRoundtableV2Live(legacy, { status: 2 })
  const lines = live.events.filter(event => event.phase === 'research' && ['reuse', 'lead', 'search'].includes(event.kind))

  assert.deepEqual(lines.map(event => [event.kind, event.tag, event.facts]), [
    ['reuse', '复用 1/2', ['F-1']],
    ['lead', '低置信线索 2/2', ['L-1']],
    ['search', '独立复搜 1/1', ['F-2']],
  ])
  assert.equal(lines[2].detail, '已有线索 L-1，本题另行搜索核实。')
})
