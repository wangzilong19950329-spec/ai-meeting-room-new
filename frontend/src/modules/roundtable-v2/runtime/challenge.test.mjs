import assert from 'node:assert/strict'
import test from 'node:test'
import { buildRoundtableV2Live } from './liveView.mjs'
import { buildRoundtableV2View, interventionView } from './roundtableV2View.mjs'
import { buildRoundtableV2Report } from './reportView.mjs'
import { challenge, challengeMeeting, challengeReason, factVerdict, memberReply, quotedReason, renderComponent } from './challenge.fixture.mjs'

const build = f => buildRoundtableV2Live(f.v2, f.meeting)
const eventText = event => [event.tag, event.text, event.detail || ''].join('\n')
const plain = html => html.replace(/<[^>]*>/g, '')
const timing = { CHALLENGE_FACT: '马上回原文复核这一条', CHALLENGE: '等大家都作答后，对方当场回应' }
const labels = { CHALLENGE_FACT: '质疑事实', CHALLENGE: '质疑理由' }

for (const type of ['CHALLENGE_FACT', 'CHALLENGE']) {
  test(`${type}: queued challenge stays at the end with its type and effective-time rule`, () => {
    const f = challengeMeeting()
    f.v2.interventions = [challenge(type)]
    const live = build(f)
    const event = live.events.at(-1)
    assert.equal(event.actor, '你')
    assert.ok(eventText(event).includes(challengeReason))
    assert.ok(eventText(event).includes(labels[type]))
    assert.match(eventText(event), /排队中/)
    assert.ok(eventText(event).includes(timing[type]), eventText(event))
    assert.ok(!live.events.some(e => eventText(e).includes(memberReply) || eventText(e).includes(factVerdict.explanation)),
      'no outcome exists before the background check or member reply')
    assert.equal(interventionView(f.v2.interventions[0]).typeLabel, labels[type])
  })

  test(`${type}: submission retains its own anchor and the outcome follows the application boundary`, () => {
    const f = challengeMeeting()
    const item = challenge(type, 'APPLIED')
    f.v2.interventions = [item]
    const events = build(f).events
    const submissions = events.filter(e => e.actor === '你' && e.text.includes(challengeReason))
    assert.equal(submissions.length, 1, 'the submission remains visible exactly once')
    const submitted = events.indexOf(submissions[0])
    assert.equal(events[submitted - 1].actor, '甲')
    assert.equal(events[submitted - 1].phase, 'blind')
    assert.equal(events[submitted + 1].actor, '乙')
    const outcomeText = type === 'CHALLENGE_FACT' ? factVerdict.explanation : memberReply
    const outcomes = events.filter(e => e !== submissions[0] && eventText(e).includes(outcomeText))
    assert.equal(outcomes.length, 1, 'the outcome is a separate event, not folded into the old submission')
    const applied = events.indexOf(outcomes[0])
    assert.ok(applied > submitted)
    assert.equal(events[applied - 1].actor, '丙')
    assert.equal(events[applied - 1].phase, 'blind')
    assert.equal(events[applied + 1].phase, 'informed')
    assert.equal(outcomes[0].actor, type === 'CHALLENGE_FACT' ? '程序' : '甲')
    const row = interventionView(item)
    assert.equal(row.typeLabel, labels[type])
    assert.match(row.statusLabel, /已(?:生效|处理)/)
    assert.ok(row.resultText.includes(outcomeText))
  })

  test(`${type}: a failed challenge remains visible with the failure note`, () => {
    const f = challengeMeeting()
    const item = { ...challenge(type, 'FAILED'), note: '本次处理失败，请稍后重试', appliedAt: '2026-10-01T01:01:00Z' }
    f.v2.interventions = [item]
    const row = interventionView(item)
    assert.equal(row.typeLabel, labels[type])
    assert.match(row.statusLabel, /失败/)
    assert.equal(row.applied, false)
    assert.ok(row.resultText.includes(item.note))
    assert.ok(build(f).events.some(e => eventText(e).includes(item.note)))
  })
}

test('a fact verdict arriving during re-estimation is shown there, independently of the submission', () => {
  const f = challengeMeeting()
  const item = challenge('CHALLENGE_FACT', 'APPLIED')
  item.appliedAtBoundary = { phase: 'r1', memberId: 22, memberName: '乙', label: '乙第 1 轮匿名再估之后' }
  f.v2.interventions = [item]
  const events = build(f).events
  const at = events.findIndex(e => e.actor === '程序' && eventText(e).includes(factVerdict.explanation))
  assert.ok(at > 0, 'the immediate recheck outcome is visible')
  assert.equal(events[at - 1].phase, 'r1')
  assert.equal(events[at - 1].actor, '乙')
  assert.equal(events[at + 1].phase, 'r1')
  assert.equal(events[at + 1].actor, '丙')
})

test('UNAVAILABLE is a completed attempt that clearly says the fact was not checked', () => {
  const f = challengeMeeting()
  const item = challenge('CHALLENGE_FACT', 'APPLIED')
  item.sourceCheck = { factId: 'L-1', status: 'UNAVAILABLE', reason: 'SOURCE_FETCH_FAILED' }
  item.note = '未能核对：程序打不开原文，保留原事实'
  f.v2.interventions = [item]
  const row = interventionView(item)
  assert.equal(row.typeLabel, '质疑事实')
  assert.match(row.resultText, /未能核对|没能核验/)
  assert.doesNotMatch(row.resultText, /核对通过|原文一致/)
  const live = build(f)
  assert.equal(live.tierOf('L-1'), 'L')
  assert.ok(live.events.some(e => eventText(e).includes(item.note)))
})

for (const [phase, kind, stage, round] of [
  ['blind', 'answer', 'blind'], ['informed', 'informed', 'informed'],
  ['r1', 'reestimate', 'r1'], ['r2', 'reestimate', 'r2'],
  ['debate', 'reply', 'cross-exam', 1], ['r2', 'reply', 'cross-exam', 2]
]) {
  test(`${phase}/${kind}: the challenge action identifies the member, stage, question and exact quote`, () => {
    const f = challengeMeeting()
    const event = build(f).events.find(e => e.phase === phase && e.kind === kind)
    assert.ok(event, 'the member event exists')
    assert.ok(event.challenge, 'the event offers 质疑这条')
    assert.equal(event.challenge.type, 'CHALLENGE')
    assert.equal(event.challenge.targetMemberId, kind === 'reply' ? 22 : 21)
    assert.equal(event.challenge.target.stage, stage)
    assert.equal(event.challenge.target.questionId, 'Q1')
    assert.equal(event.challenge.target.quote, kind === 'reply' ? f.v2.crossExams[0].reply : quotedReason)
    if (round) assert.equal(event.challenge.target.round, round)
  })
}

test('non-reason, skipped and fallback events have no member-reason challenge action', () => {
  const f = challengeMeeting()
  f.v2.answers[0].skipped = true
  f.v2.informedAnswers[0].fallback = true
  f.v2.finalAnswers[0].answers[0].reasons = []
  const events = build(f).events
  const excluded = events.filter(e => ['card', 'search', 'ask', 'red', 'fail'].includes(e.kind)
    || (e.actor === '甲' && ['informed', 'r1'].includes(e.phase)))
  assert.ok(excluded.length > 0)
  for (const event of excluded) assert.ok(!event.challenge, `${event.phase}/${event.kind}`)
})

test('live SSR renders 质疑这条 on each eligible member event and makes fact chips actionable', async () => {
  const f = challengeMeeting()
  const live = build(f)
  const html = await renderComponent('RoundtableV2Live', { live, view: buildRoundtableV2View(f.v2), members: f.meeting.members })
  const articles = [...html.matchAll(/<article\b[^>]*>[\s\S]*?<\/article>/g)].map(m => m[0])
  assert.equal(articles.length, live.events.length)
  live.events.forEach((event, index) => {
    const eligible = ['answer', 'informed', 'reestimate', 'reply'].includes(event.kind)
    assert.equal(plain(articles[index]).includes('质疑这条'), eligible, `${event.phase}/${event.kind}`)
  })
  assert.match(html, /<button\b[^>]*aria-label="查看事实 L-1"/, 'fact chips open the fact popover/menu')
})

for (const type of ['CHALLENGE_FACT', 'CHALLENGE']) {
  test(`${type}: SSR form enters 质疑 mode, displays the selected target and its timing`, async () => {
    const f = challengeMeeting()
    const target = challenge(type)
    const html = await renderComponent('RoundtableV2Result', {
      view: buildRoundtableV2View(f.v2), members: f.meeting.members,
      parts: ['intervention'], embedded: true, challengeTarget: target
    })
    const form = html.match(/class="v2-intervene-form"[\s\S]*/)?.[0]
    assert.ok(form, 'the real intervention form renders')
    assert.match(form, /value="CHALLENGE"/, '质疑 is an actual form mode')
    const radio = [...form.matchAll(/<label\b[^>]*>[\s\S]*?<\/label>/g)]
      .map(match => match[0]).find(label => label.includes('value="CHALLENGE"'))
    assert.ok(radio && /checked|is-active/.test(radio), 'the selected target activates challenge mode')
    assert.ok(plain(form).includes(timing[type]), plain(form))
    assert.ok(plain(form).includes('对象'), 'the target is visibly identified')
    if (type === 'CHALLENGE_FACT') assert.ok(plain(form).includes('L-1'))
    else for (const text of ['甲', 'Q1', quotedReason]) assert.ok(plain(form).includes(text), text)
  })
}

test('the finished report uses the latest user verdict in its fact popover and offers a fact challenge', () => {
  const f = challengeMeeting()
  f.meeting.status = 2
  f.v2.result = { conclusions: [], disputes: [], changes: [] }
  f.v2.sourceCheck = { checks: [{ factId: 'L-1', status: 'VERIFIED', explanation: '旧核对认为一致' }] }
  f.v2.facts[1].sourceCheck = structuredClone(factVerdict)
  f.v2.interventions = [challenge('CHALLENGE_FACT', 'APPLIED')]
  const report = buildRoundtableV2Report(f.v2, f.meeting)
  const fact = report.fact('L-1')
  assert.match(fact.check.label, /原文不符|原文不支持|与原文矛盾/)
  assert.ok(JSON.stringify(fact).includes('你质疑'), 'the popover distinguishes a user-triggered check')
  assert.equal(fact.challenge?.type, 'CHALLENGE_FACT')
  assert.equal(fact.challenge.factId, 'L-1')
  assert.ok(!report.fact('L-999').challenge, 'missing facts cannot be challenged')
  assert.ok(build(f).events.every(event => !event.challenge), 'finished meetings offer no member-reason challenge')
})

test('a promoted fact keeps its new chip tier and newest user-check label in the report', () => {
  const f = challengeMeeting()
  f.v2.facts[1] = { ...f.v2.facts[1], tier: 'F', sourceCheck: { ...factVerdict, status: 'VERIFIED' } }
  f.v2.sourceCheck = { checks: [{ factId: 'L-1', status: 'UNAVAILABLE' }] }
  const report = buildRoundtableV2Report(f.v2, f.meeting)
  assert.equal(report.tierOf('L-1'), 'F')
  assert.equal(build(f).tierOf('L-1'), 'F')
  assert.match(report.fact('L-1').check.label, /原文一致|原文核实/)
})

test('finished-meeting SSR still renders the selected fact-challenge form', async () => {
  const f = challengeMeeting()
  f.v2.result = { conclusions: [], disputes: [], changes: [] }
  const html = await renderComponent('RoundtableV2Result', { view: buildRoundtableV2View(f.v2),
    members: f.meeting.members, parts: ['intervention'], embedded: true, challengeTarget: challenge('CHALLENGE_FACT') })
  const form = html.match(/class="v2-intervene-form"[\s\S]*/)?.[0]
  assert.ok(form, 'a finished meeting still accepts a fact challenge')
  assert.ok(plain(form).includes('L-1'))
  assert.ok(plain(form).includes(timing.CHALLENGE_FACT))
  assert.ok(!plain(form).includes('向议员提问'))
})
