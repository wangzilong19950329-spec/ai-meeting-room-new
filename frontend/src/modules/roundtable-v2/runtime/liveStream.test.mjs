import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2Live, groupLiveStream } from './liveView.mjs'

const fixture = id => JSON.parse(readFileSync(
  new URL(`../../../../scripts/fixtures/roundtable-v2-meeting-${id}.json`, import.meta.url), 'utf8'))
const live = f => buildRoundtableV2Live(f.v2, f.meeting, {})
const sharedBase = f => (f.v2.facts || []).filter(fact => !fact.askedBy)

test('meeting 102: the shared fact base is one collapsed group once research has started', () => {
  const f = fixture(102)
  const items = groupLiveStream(live(f).events)
  const bases = items.filter(item => item.base)
  assert.equal(bases.length, 1)
  assert.equal(bases[0].events.length, sharedBase(f).length)
  assert.equal(bases[0].count, sharedBase(f).length)
  assert.equal(bases[0].open, false, 'a finished base folds away')
  assert.ok(items.every(item => item.base || !item.event || item.event.phase !== 'base'), 'no base card left outside the group')
  // Research rounds keep their own groups: the round in flight is open, finished rounds are folded.
  const rounds = items.filter(item => item.round != null)
  assert.deepEqual(rounds.map(r => r.round), [1, 2, 3])
  assert.deepEqual(rounds.map(r => r.open), [false, false, true])
  assert.equal(rounds.reduce((sum, r) => sum + r.questions, 0), 43)
})

test('a base still being gathered stays open', () => {
  const f = fixture(102)
  const v2 = { ...f.v2, research: [], answers: [] }
  const items = groupLiveStream(live({ v2, meeting: { ...f.meeting, status: 1 } }).events)
  const base = items.find(item => item.base)
  assert.equal(base.open, true)
})

test('group keys are unique and stay the same when later records arrive', () => {
  const f = fixture(102)
  const before = groupLiveStream(live({ v2: { ...f.v2, research: [] }, meeting: { ...f.meeting, status: 1 } }).events)
  const after = groupLiveStream(live(f).events)
  const keys = after.map(item => item.key)
  assert.equal(new Set(keys).size, keys.length)
  assert.equal(before.find(item => item.base).key, after.find(item => item.base).key)
})

test('meeting 100: grouping keeps every event exactly once', () => {
  const events = live(fixture(100)).events
  const items = groupLiveStream(events)
  const flat = items.flatMap(item => item.events || [item.event])
  assert.equal(flat.length, events.length)
  assert.deepEqual(flat, events)
})
