import assert from 'node:assert/strict'
import test from 'node:test'
import { h } from 'vue'
import { renderCruxPage, visibleText, legacyReportComponent } from './cruxPageSsr.fixture.mjs'
import { renderAuditComponent } from './reestimateAuditSsr.fixture.mjs'
import { buildRoundtableV2View } from './roundtableV2View.mjs'
import { buildRoundtableV2Report } from './reportView.mjs'
import { buildRejectedLedger } from './rejectedLedger.mjs'
import { cardFixture, legacyFixture, modelNames } from './cruxPage.fixture.mjs'
import { pausedModeFixture, beforeCardFixture, pendingGateFixture, researchModeFixture, blockedReason, pendingQuestion, gateReason } from './cruxMode.fixture.mjs'

const props = f => ({ v2: f.v2, meeting: f.meeting, modelCalls: f.calls, modelNames })
const forbiddenFallback = () => { throw new Error('CRUX must never render the CARD page or its red-team panel') }
const noCardArtifacts = html => assert.doesNotMatch(visibleText(html), /攻击共识|交锋与红队|\{|"targetId"/)

for (const [stage, make] of [['before card', beforeCardFixture], ['card gate', pendingGateFixture],
  ['research', researchModeFixture], ['paused', pausedModeFixture]]) {
  test(`SSR first load chooses CRUX and never evaluates the CARD fallback: ${stage}`, async () => {
    const rendered = await renderCruxPage(props(make()), forbiddenFallback)
    assert.match(visibleText(rendered.html), /泳道总览/)
    assert.match(visibleText(rendered.html), /原文对话/)
    noCardArtifacts(rendered.html)
  })
}

test('SSR the paused page and host channel explain the price gap, saved card and blocked reason', async () => {
  const f = pausedModeFixture()
  const rendered = await renderCruxPage(props(f), forbiddenFallback)
  const text = visibleText(rendered.html)
  for (const phrase of ['暂停', 'G-1', '待审查', blockedReason, f.meeting.title]) assert.ok(text.includes(phrase), phrase)
  assert.doesNotMatch(text, /未回应|未答复|0\.0000|最终分歧/)
  await rendered.click('原文对话')
  const host = await rendered.click('主持／程序')
  for (const phrase of [blockedReason, '事实底稿', 'G-1', f.v2.issueCard.subQuestions[0].title]) assert.ok(visibleText(host).includes(phrase), phrase)
  noCardArtifacts(host)
})

test('SSR pending gate and unfinished research are readable without manufacturing downstream answers', async () => {
  const gate = await renderCruxPage(props(pendingGateFixture()), forbiddenFallback)
  assert.ok(visibleText(gate.html).includes(gateReason))
  noCardArtifacts(gate.html)
  const running = await renderCruxPage(props(researchModeFixture()), forbiddenFallback)
  assert.ok(visibleText(running.html).includes(pendingQuestion))
  assert.match(visibleText(running.html), /进行中|未完成/)
  assert.match(visibleText(running.html), /F-1/)
  assert.doesNotMatch(visibleText(running.html), /已暂停|未回应|未答复|0\.0000/)
  await running.click('原文对话')
  const member = await running.click('宏观策略分析师')
  assert.ok(visibleText(member).includes(pendingQuestion))
  noCardArtifacts(member)
})

test('SSR before a card exists shows a waiting notice rather than an empty CARD page', async () => {
  const rendered = await renderCruxPage(props(beforeCardFixture()), forbiddenFallback)
  assert.match(visibleText(rendered.html), /未开始|等待.*问题卡|问题卡.*(?:尚未|未生成)/)
  noCardArtifacts(rendered.html)
})

test('SSR explicit CARD preserves the real existing report and does not inspect peer sections', async () => {
  const f = cardFixture()
  f.v2.discussionMode = 'CARD'
  const legacyProps = { report: buildRoundtableV2Report(f.v2, f.meeting, { modelNames }),
    view: buildRoundtableV2View(f.v2, null), ledger: buildRejectedLedger(f.v2), members: f.meeting.members }
  const expected = await renderAuditComponent('RoundtableV2Report', legacyProps)
  const Report = await legacyReportComponent()
  f.v2 = new Proxy(f.v2, { get(target, key) {
    if (['peerReviews', 'peerResponses', 'peerReplies', 'critiqueLedger'].includes(key)) throw new Error(`CARD accessed ${key}`)
    return target[key]
  } })
  const rendered = await renderCruxPage(props(f), () => h(Report, legacyProps))
  assert.equal(visibleText(rendered.html), visibleText(expected))
})

test('SSR older backends without a mode still render a completed crux through the legacy heuristic', async () => {
  const rendered = await renderCruxPage(props(legacyFixture()), forbiddenFallback)
  assert.match(visibleText(rendered.html), /泳道总览/)
  noCardArtifacts(rendered.html)
})
