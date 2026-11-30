import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2Report } from './reportView.mjs'
import { buildRoundtableV2Live } from './liveView.mjs'

// The meeting detail API names the id `meetingId`; the saved fixtures name it `id`. Both must reach the loader.
const fixture = JSON.parse(readFileSync(
  new URL('../../../../scripts/fixtures/roundtable-v2-meeting-100.json', import.meta.url), 'utf8'))
const apiMeeting = (({ id, ...rest }) => ({ meetingId: id, ...rest }))(fixture.meeting)

async function loadedIds(build) {
  const asked = []
  const loader = async request => { asked.push(request.meetingId); return { recorded: false } }
  const entries = build(loader)
  assert.ok(entries.length > 0, 'the meeting has re-estimate entries')
  for (const entry of entries) await entry.load()
  return asked
}

test('report: the materials loader gets the meeting id from the API shape', async () => {
  const asked = await loadedIds(loader => {
    const report = buildRoundtableV2Report(fixture.v2, apiMeeting, { loadReestimateInput: loader })
    return Object.values(report.tracks).flatMap(t => (t.items || t).filter?.(i => i.materials) || []).map(i => i.materials)
  })
  assert.ok(asked.every(id => id === 100), JSON.stringify(asked))
})

test('live view: the materials loader gets the meeting id from the API shape', async () => {
  const asked = await loadedIds(loader => buildRoundtableV2Live(fixture.v2, apiMeeting, { loadReestimateInput: loader })
    .events.filter(e => e.materials).map(e => e.materials))
  assert.ok(asked.every(id => id === 100), JSON.stringify(asked))
})
