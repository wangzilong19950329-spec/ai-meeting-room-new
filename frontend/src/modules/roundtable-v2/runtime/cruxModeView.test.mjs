import assert from 'node:assert/strict'
import test from 'node:test'
import { isCruxView, buildCruxOverview, buildCruxDialogue } from './cruxPageView.mjs'
import { legacyFixture, reviewedFixture, cardFixture, deepFreeze } from './cruxPage.fixture.mjs'
import { pausedModeFixture, beforeCardFixture, pendingGateFixture, researchModeFixture, blockedReason, pendingQuestion, gateReason } from './cruxMode.fixture.mjs'

const prose = m => [m.structuredText, m.raw?.notice, ...(m.notices || [])].filter(Boolean).join('\n')
const hostText = view => view.channels.find(c => c.kind === 'host').messages.map(prose).join('\n')
const noCardArtifacts = text => assert.doesNotMatch(text, /攻击共识|交锋与红队|\{|"targetId"/)

for (const [stage, make] of [['before card', beforeCardFixture], ['pending gate', pendingGateFixture],
  ['research in progress', researchModeFixture], ['paused with a price gap', pausedModeFixture]]) {
  test(`explicit CRUX selects the crux builders on first load: ${stage}`, () => {
    const f = deepFreeze(make())
    assert.equal(isCruxView(f.v2), true)
    const overview = buildCruxOverview(f.v2, f.meeting)
    const dialogue = buildCruxDialogue(f.v2, f.meeting, [])
    assert.ok(overview)
    assert.ok(dialogue)
    assert.deepEqual(overview.lanes.filter(l => l.kind === 'member').map(l => l.memberId), [411, 417, 493])
    assert.deepEqual(overview.arrows, [])
    assert.deepEqual(overview.cruxConnectors, [])
    assert.equal(overview.result.final, null)
    assert.equal(overview.result.scores, null)
  })
}

test('explicit CARD is authoritative even if stale crux-shaped records are present', () => {
  const f = legacyFixture()
  f.v2.discussionMode = 'CARD'
  for (const key of ['peerReviews', 'peerResponses', 'peerReplies', 'critiqueLedger']) Object.defineProperty(f.v2, key, {
    get() { throw new Error(`CARD must not read ${key}`) }
  })
  assert.equal(isCruxView(f.v2), false)
  assert.equal(buildCruxOverview(f.v2, f.meeting), null)
  assert.equal(buildCruxDialogue(f.v2, f.meeting, []), null)
})

for (const mode of [null, '', 'crux', 'UNKNOWN']) {
  test(`a present non-CRUX mode does not invoke the older-backend heuristic: ${String(mode)}`, () => {
    const f = legacyFixture()
    f.v2.discussionMode = mode
    assert.equal(isCruxView(f.v2), false)
    assert.equal(buildCruxOverview(f.v2, f.meeting), null)
  })
}

test('only an absent mode retains the legacy answer/result heuristic; red-team metadata alone is not proof', () => {
  for (const make of [legacyFixture, reviewedFixture]) {
    const f = make()
    assert.equal(Object.hasOwn(f.v2, 'discussionMode'), false)
    assert.equal(isCruxView(f.v2), true)
    assert.ok(buildCruxOverview(f.v2, f.meeting))
  }
  assert.equal(isCruxView(cardFixture().v2), false)
  const f = pausedModeFixture()
  delete f.v2.discussionMode
  assert.equal(isCruxView(f.v2), false)
  assert.equal(isCruxView(null), false)
})

test('paused overview and host notices retain the card, G-1 price gap and exact blocked reason without invented peer work', () => {
  const f = deepFreeze(pausedModeFixture())
  const overview = buildCruxOverview(f.v2, f.meeting)
  assert.ok(overview, 'an explicit mode must work before any answer')
  const text = [overview.title, ...overview.notices].join('\n')
  assert.match(text, /暂停/)
  assert.ok(text.includes(blockedReason))
  assert.match(text, /G-1/)
  assert.match(text, /价格/)
  const red = overview.lanes.find(l => l.kind === 'redTeam').cells.find(c => c.stage === 'review')
  assert.match([red.summary, ...red.details, ...red.notices].join('\n'), /待审查/)
  assert.doesNotMatch([red.summary, ...red.details, ...red.notices].join('\n'), /失败|未审|已通过/)
  const host = hostText(buildCruxDialogue(f.v2, f.meeting, []))
  for (const value of [blockedReason, 'G-1', f.v2.issueCard.subQuestions[0].title]) assert.ok(host.includes(value), value)
  noCardArtifacts(text + '\n' + host)
  assert.deepEqual(overview.result.classes, [])
})

test('a research checkpoint shows completed evidence and still-pending questions before blind answers', () => {
  const f = deepFreeze(researchModeFixture())
  const overview = buildCruxOverview(f.v2, f.meeting)
  assert.ok(overview)
  const cell = overview.lanes.find(l => l.memberId === 411).cells.find(c => c.stage === 'research')
  const text = [cell.summary, ...cell.details, ...cell.notices].join('\n')
  assert.match(text, /进行中|未完成/)
  assert.ok(text.includes('起点价格是什么？'))
  assert.ok(text.includes('F-1'))
  assert.ok(text.includes(pendingQuestion))
  assert.match(text, /待查|待研究|待完成|待处理/)
  const dialogue = buildCruxDialogue(f.v2, f.meeting, [])
  const own = dialogue.channels.find(c => c.memberId === 411).messages.map(prose).join('\n')
  assert.ok(own.includes(pendingQuestion), 'the structured member channel also exposes the saved research checkpoint')
  noCardArtifacts(text + '\n' + own)
})

test('a pending card has a gate notice and a running meeting does not retain an old pause notice', () => {
  const pending = pendingGateFixture()
  const overview = buildCruxOverview(pending.v2, pending.meeting)
  assert.ok(overview)
  assert.ok(overview.notices.join('\n').includes(gateReason))
  assert.ok(hostText(buildCruxDialogue(pending.v2, pending.meeting, [])).includes(gateReason))
  const running = researchModeFixture()
  running.meeting.workflow.blockedReason = blockedReason
  const resumed = buildCruxOverview(running.v2, running.meeting)
  assert.ok(!resumed.notices.join('\n').includes(blockedReason))
  assert.ok(!hostText(buildCruxDialogue(running.v2, running.meeting, [])).includes(blockedReason))
})

test('the pause fixture reconstructs saved mode/gate/card/facts without inventing answers, calls or a price outcome', () => {
  const f = pausedModeFixture()
  assert.equal(f.meeting.meetingId, 108)
  assert.equal(f.meeting.status, 5)
  assert.equal(f.meeting.workflow.blockedReason, blockedReason)
  assert.equal(f.v2.discussionMode, 'CRUX')
  assert.equal(f.v2.cardGate.pending, false)
  assert.ok(f.v2.cardGate.confirmedAt)
  assert.equal(f.v2.facts[0].id, 'G-1')
  assert.deepEqual(f.v2.redTeam, { model: 'fixture-sonnet', failed: false, reason: '待审查', blocks: [] })
  assert.deepEqual(f.v2.answers, [])
  assert.deepEqual(f.v2.research, [])
  assert.equal(f.v2.outcomeQuestion, undefined)
  assert.equal(f.v2.result, undefined)
  assert.deepEqual(f.calls, [])
})
