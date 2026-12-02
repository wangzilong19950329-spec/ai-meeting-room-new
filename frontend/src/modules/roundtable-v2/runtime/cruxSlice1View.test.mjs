import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2View } from './roundtableV2View.mjs'

const sample = JSON.parse(readFileSync(new URL(
  '../../../../../src/test/resources/crux-slice1/completed-view.json', import.meta.url), 'utf8'))

test('a completed CRUX slice 1 result displays the outcome without cross-exams or final answers', () => {
  const before = JSON.stringify(sample)
  const view = buildRoundtableV2View(sample, null)
  assert.equal(view.finished, true)
  assert.equal(view.canIntervene, false)
  assert.equal(view.header.topic, '现货黄金未来半年走势')
  assert.equal(view.outcome.memberCount, 3)
  assert.deepEqual(view.outcome.bars.map(bar => [bar.id, bar.meanText, bar.rangeText, bar.isMode]), [
    ['A', '4.3%', '4%–5%', false], ['B', '23.7%', '23%–25%', false],
    ['C', '39.0%', '38%–40%', true], ['D', '27.0%', '26%–28%', false],
    ['E', '6.0%', '6%–6%', false]
  ])
  assert.deepEqual(view.conclusions, [])
  assert.deepEqual(view.disputes, [])
  assert.deepEqual(view.crossExams, [])
  assert.deepEqual(view.stats, { answeredCount: 3, skippedCount: 0, loops: 0 })
  const answers = view.process.find(step => step.key === 'answers').members
  assert.equal(answers.length, 3)
  assert.ok(answers.every(answer => answer.choices.length === 0 && answer.outcomeText.includes('±10%以内')))
  assert.ok(view.process.every(step => !step.running))
  assert.equal(JSON.stringify(sample), before, 'the adapter must preserve drivers and shadow votes in its input')
})

test('private shadow selections cannot become conclusions or visible blind card choices', () => {
  const input = JSON.parse(JSON.stringify(sample))
  input.answers[0] = { memberId: 1, memberName: '甲', skipped: true, reason: '驱动 1 缺少我的预测' }
  input.result.answeredCount = 2
  input.result.skippedCount = 1
  const view = buildRoundtableV2View(input, null)
  assert.equal(view.finished, true)
  assert.deepEqual(view.conclusions, [])
  assert.deepEqual(view.disputes, [])
  assert.deepEqual(view.skippedMembers, [{ memberName: '甲', reason: '驱动 1 缺少我的预测' }])
  assert.ok(view.process.find(step => step.key === 'answers').members.every(member => member.choices.length === 0))
  assert.equal(JSON.stringify(view).includes('影子票的理由'), false)
})
