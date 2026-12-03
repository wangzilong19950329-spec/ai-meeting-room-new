import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { reviewedFixture, failureFixture, redReplyFixture, legacyFixture, cardFixture } from './cruxPage.fixture.mjs'

test('page fixtures retain the three experiment blind answers, basis and prediction text', () => {
  const replay = JSON.parse(readFileSync(new URL('../../../../../src/test/resources/crux-slice2b/subtle-replay.json', import.meta.url), 'utf8'))
  const f = reviewedFixture()
  for (const [i, id] of [41, 17, 93].entries()) {
    const a = f.v2.answers.find(a => a.memberId === id), source = replay.blind.members[i]
    assert.equal(a.drivers.length, 4)
    assert.equal(a.drivers[0].id, `${id}-D1`, 'stored driver ids omit the M prefix used by review targets')
    assert.equal(a.drivers[0].basis, source.drivers[0].evidence)
    assert.equal(a.drivers[0].prediction, source.drivers[0].prediction)
    assert.ok(a.rawText.includes(source.reason))
  }
  const factIssue = f.v2.critiqueLedger.find(r => r.targetId === 'M17-D3')
  assert.ok(replay.calls[0].raw_reply_text.includes(factIssue.explanation))
  assert.ok(replay.calls[8].raw_reply_text.includes(f.v2.critiqueLedger.find(r => r.targetId === 'M93-D3').responseReason))
})

test('red-team and score fixture values match the frozen 2d and 2e examples', () => {
  const f = reviewedFixture()
  const red = readFileSync(new URL('../../../../../src/test/resources/crux-slice2d/red-team.txt', import.meta.url), 'utf8')
  assert.equal(f.v2.redTeam.rawText, red.replace('${FIRST_DRIVER}', 'M17-D1').replace('${THIRD_DRIVER}', 'M93-D1'))
  assert.equal(f.v2.redTeam.blocks.length, 3)
  assert.equal(f.v2.critiqueLedger.length, 13)
  assert.deepEqual(f.v2.result.outcome.options.map(o => o.mean), [.04, .2133, .37, .2767, .1])
  assert.equal(f.v2.outcomeJudgement.deliberationEffect, -.0393)
  assert.equal(f.v2.peerReestimates.find(r => r.authorId === 93).fallback, true)
})

test('fixture references use actual member ids and preserve independent call attempts and reply-local numbers', () => {
  for (const make of [reviewedFixture, failureFixture, redReplyFixture]) {
    const { v2, meeting, calls } = make()
    const members = new Set(meeting.members.map(m => m.id))
    const targets = new Set(v2.answers.flatMap(a => [`M${a.memberId}-O`, ...a.drivers.map((_, i) => `M${a.memberId}-D${i + 1}`)]))
    assert.equal(new Set(calls.map(c => c.id)).size, calls.length)
    assert.equal(new Set(calls.map(c => c.sequenceNumber)).size, calls.length)
    for (const c of calls) {
      assert.ok(['ok', 'failed', 'running'].includes(c.status), 'call status follows the actual model-calls API')
      assert.ok(c.memberId == null || members.has(c.memberId))
      if (c.parentCallId) assert.ok(calls.some(first => first.id === c.parentCallId && first.sequenceNumber < c.sequenceNumber))
    }
    for (const r of v2.critiqueLedger) {
      assert.ok(targets.has(r.targetId)); assert.ok(members.has(r.authorId))
      assert.ok(r.reviewerMemberId == null || members.has(r.reviewerMemberId))
    }
    for (const reply of v2.peerReplies) for (const opinion of reply.opinions) {
      const response = v2.peerResponses.find(r => r.authorId === reply.authorId)
      assert.equal(response.opinions.find(o => o.number === opinion.opinionNumber).targetId, opinion.targetId)
    }
  }
})

test('legacy and CARD fixtures do not invent a discussionMode field absent from the actual API', () => {
  const old = legacyFixture(), card = cardFixture()
  assert.equal(old.v2.discussionMode, undefined)
  assert.equal(old.v2.result.blindOutcome, undefined)
  assert.ok(Array.isArray(old.v2.result.shadowVotes))
  assert.equal(card.v2.result.shadowVotes, undefined)
  assert.equal(card.v2.peerReviews, undefined)
})
