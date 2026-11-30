import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2Live } from './liveView.mjs'
import { buildRoundtableV2Report } from './reportView.mjs'

const fixture = id => JSON.parse(readFileSync(
  new URL(`../../../../scripts/fixtures/roundtable-v2-meeting-${id}.json`, import.meta.url), 'utf8'))
const modelNames = { b6465a2d: 'DeepSeek v4-pro', '406a987f': 'GPT-5.6 luna' }
const build = f => buildRoundtableV2Live(f.v2, f.meeting, { modelNames })
const questionText = question => question.replace(/^【.*?】【.*?】/, '')
const questionEvents = (live, member) => live.events.filter(e => e.phase === 'research'
  && e.actor === member && ['search', 'reuse', 'lead'].includes(e.kind))
const eventText = event => [event.tag, event.text, event.detail || ''].join('\n')
const phases = ['card', 'base', 'research', 'blind', 'informed', 'debate', 'r1', 'checks', 'r2', 'end']

function assertFlowOrder(events, expected) {
  let previous = -1
  for (const event of events) {
    const index = phases.indexOf(event.phase)
    assert.ok(index >= 0, `unknown phase: ${event.phase}`)
    assert.ok(index >= previous, `phase went backwards: ${phases[previous]} -> ${event.phase}`)
    previous = index
    for (const field of ['kind', 'actor', 'tag', 'text']) assert.equal(typeof event[field], 'string', field)
    assert.ok(!Object.hasOwn(event, 't'), 'stored records have no simulated playback clock')
  }
  assert.deepEqual([...new Set(events.map(e => e.phase))], expected)
}

function assertAnswerEvents(live, records, phase, kind) {
  const events = live.events.filter(e => e.phase === phase && [kind, 'fail'].includes(e.kind))
  assert.deepEqual(events.map(e => e.actor).sort(), records.map(a => a.memberName).sort(), phase)
  for (const record of records) {
    const event = events.find(e => e.actor === record.memberName)
    if (record.skipped) {
      assert.equal(event.kind, 'fail', `${phase}: a skipped member has a failure record, not an answer`)
    } else if (record.fallback) {
      assert.match(event.text, /无效/)
      assert.match(event.text, /沿用/)
    } else {
      assert.equal(event.kind, kind, `${phase}: ${record.memberName}`)
      assert.ok(event.text.trim(), 'a stored answer has visible content')
    }
  }
}

function assertCurrentResearch(live, member) {
  assert.equal(typeof live.current, 'string')
  assert.ok(live.current.includes(member), live.current)
  assert.match(live.current, /取证|研究/)
  assert.match(live.current, /第?\s*3\s*轮/)
}

test('meeting 102: a manual pause keeps all 43 done lines and the five pending questions in round 3', () => {
  const f = fixture(102)
  const live = build(f)
  const research = f.v2.research[0]
  const done = research.rounds.flatMap(r => r.questions)
  const current = research.rounds.find(r => r.round === 3)

  assert.equal(f.meeting.workflow.blockedReason, null)
  assert.equal(research.memberName, '宏观策略分析师')
  assert.equal(live.status.state, 'paused')
  assert.equal(live.status.reason, '')
  assert.match(live.status.label, /手动暂停/)
  const pauses = live.events.filter(e => e.kind === 'pause')
  assert.equal(pauses.length, 1)
  assert.equal(live.events.at(-1), pauses[0])
  assert.match(eventText(pauses[0]), /手动暂停/)
  assert.match(eventText(pauses[0]), /(?:未|没有)[^。\n]*记录[^。\n]*原因|原因[^。\n]*(?:未|没有)[^。\n]*记录/)
  assert.doesNotMatch(eventText(pauses[0]), /审核搜索暂时不可用|余额不足|模型调用失败/)

  const lines = questionEvents(live, research.memberName)
  assert.equal(done.length, 43)
  assert.equal(lines.length, done.length)
  assert.deepEqual(lines.map(e => e.text), done.map(q => questionText(q.question)))
  assert.deepEqual(lines.map(e => e.facts), done.map(q => q.searched))
  const plans = live.events.filter(e => e.kind === 'plan' && e.actor === research.memberName)
  assert.ok(plans.length > 0, 'the member has a research plan before its question lines')
  assert.ok(live.events.indexOf(plans[0]) < live.events.indexOf(lines[0]))

  assert.equal(current.questions.length, 9)
  assert.equal(current.pending.length, 5)
  assert.equal(done.length + current.pending.length, 48)
  const progress = live.events.filter(e => e.kind === 'progress' && e.actor === research.memberName)
  assert.equal(progress.length, 1)
  assert.equal(progress[0].phase, 'research')
  const label = `${progress[0].tag}\n${progress[0].text}`
  assert.match(label, /第?\s*3\s*轮/)
  for (const count of [current.questions.length, current.questions.length + current.pending.length]) {
    assert.match(label, new RegExp(`\\b${count}\\b`), 'progress shows done/planned for this round')
  }
  assert.match(label, /(?:待|未|还剩|剩余)[^\d\n]*5|5\s*(?:题|道|个)[^\n]*(?:待|未|剩)/)
  for (const pending of current.pending) {
    assert.ok(eventText(progress[0]).includes(questionText(pending)), `pending question missing: ${pending}`)
    assert.ok(!lines.some(e => e.text === questionText(pending)), 'pending questions are not done lines')
  }
  assert.ok(live.events.indexOf(progress[0]) > live.events.indexOf(lines.at(-1)))
  assertCurrentResearch(live, research.memberName)
  for (const member of f.meeting.members.slice(1)) {
    assert.ok(!live.events.some(e => e.phase === 'research' && e.actor === member.memberName), member.memberName)
  }
  assert.ok(!live.events.some(e => ['answer', 'informed', 'reestimate', 'summary'].includes(e.kind)))
  assert.ok(!live.events.some(e => e.kind !== 'pause'
    && ['blind', 'informed', 'debate', 'r1', 'checks', 'r2', 'end'].includes(e.phase)))
  assert.deepEqual(live.flags, [], 'unstarted members and uncited gaps are not premature audit flags')
})

test('meeting 100: stored phases never go backwards and every answer, re-estimate and audit flag is kept', () => {
  const f = fixture(100)
  const live = build(f)
  assert.equal(live.status.state, 'finished')
  assert.equal(live.status.reason, '')
  assert.ok(!live.events.some(e => e.kind === 'pause'))
  assertFlowOrder(live.events, ['card', 'base', 'research', 'blind', 'debate', 'r1', 'checks', 'r2', 'end'])
  assert.equal(live.events[0].kind, 'card')
  assert.equal(live.events.at(-1).kind, 'summary')
  assert.deepEqual(live.events.filter(e => e.phase === 'base').flatMap(e => e.facts || []),
    f.v2.facts.filter(fact => !fact.askedBy).map(fact => fact.id))
  for (const research of f.v2.research) {
    const questions = research.rounds.flatMap(r => r.questions)
    const events = questionEvents(live, research.memberName)
    assert.deepEqual(events.map(e => e.text), questions.map(q => questionText(q.question)))
    assert.deepEqual(events.map(e => e.facts), questions.map(q => q.searched || q.reused || q.leads))
    questions.forEach((q, i) => {
      assert.ok((q.searched ? ['search'] : ['reuse', 'lead']).includes(events[i].kind), q.question)
    })
  }
  assertAnswerEvents(live, f.v2.answers, 'blind', 'answer')
  assertAnswerEvents(live, f.v2.finalAnswers, 'r1', 'reestimate')
  assertAnswerEvents(live, f.v2.secondFinalAnswers, 'r2', 'reestimate')
  assert.equal(live.events.filter(e => e.kind === 'ask').length, f.v2.crossExams.length)
  assert.equal(live.events.filter(e => e.kind === 'reply').length, f.v2.crossExams.length)
  assert.equal(live.events.filter(e => e.kind === 'red').length, 1)
  assert.deepEqual(live.events.filter(e => e.kind === 'check').flatMap(e => e.facts),
    f.v2.sourceCheck.checks.map(c => c.factId))
  const report = buildRoundtableV2Report(f.v2, f.meeting, { modelNames })
  assert.equal(report.flags.length, 7)
  assert.deepEqual(live.flags, report.flags)
})

test('meeting 99: a review without member research builds through informed answers to its summary', () => {
  const f = fixture(99)
  let live
  assert.doesNotThrow(() => { live = build(f) })
  assert.equal(live.status.state, 'finished')
  assert.equal(live.events.at(-1).kind, 'summary')
  assert.equal(live.events.at(-1).phase, 'end')
  assert.ok(!live.events.some(e => e.phase === 'research' || e.phase === 'r2'))
  assertAnswerEvents(live, f.v2.informedAnswers, 'informed', 'informed')
})

test('meeting 102 while running: no pause event and the current step stays at the first member round 3', () => {
  const f = structuredClone(fixture(102))
  f.meeting.status = 1
  const live = build(f)
  assert.equal(live.status.state, 'running')
  assert.equal(live.status.reason, '')
  assert.doesNotMatch(live.status.label, /暂停/)
  assert.ok(!live.events.some(e => e.kind === 'pause'))
  assertCurrentResearch(live, f.v2.research[0].memberName)
})

test('meeting 102 automatically paused: the status and final pause event preserve the exact recorded reason', () => {
  const f = structuredClone(fixture(102))
  const reason = '审核搜索暂时不可用（N8N_REVIEW_ERROR），重试 3 次仍失败，会议暂停；恢复后会重新查询「海外收入是多少？」'
  f.meeting.workflow.blockedReason = reason
  const live = build(f)
  assert.equal(live.status.state, 'paused')
  assert.equal(live.status.reason, reason)
  const pauses = live.events.filter(e => e.kind === 'pause')
  assert.equal(pauses.length, 1)
  assert.equal(live.events.at(-1), pauses[0])
  assert.ok(pauses[0].text.includes(reason), pauses[0].text)
  assert.doesNotMatch(`${live.status.label}\n${eventText(pauses[0])}`, /手动暂停|未记录/)
})

for (const [code, state] of [[0, 'created'], [7, 'cancelled']]) {
  test(`a ${state} meeting with no stored stages has no invented answers or audit flags`, () => {
    const f = structuredClone(fixture(102))
    f.meeting.status = code
    f.v2 = {}
    const live = build(f)
    assert.equal(live.status.state, state)
    assert.equal(live.status.reason, '')
    assert.equal(typeof live.status.label, 'string')
    assert.ok(live.status.label.trim())
    assert.ok(!live.events.some(e => ['card', 'plan', 'answer', 'summary', 'pause'].includes(e.kind)))
    assert.deepEqual(live.flags, [])
  })
}
