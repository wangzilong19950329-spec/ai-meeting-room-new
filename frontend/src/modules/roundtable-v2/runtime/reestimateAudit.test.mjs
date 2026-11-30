import assert from 'node:assert/strict'
import test from 'node:test'
import { buildRoundtableV2Report } from './reportView.mjs'
import { buildRoundtableV2Live } from './liveView.mjs'
import { buildRoundtableV2View } from './roundtableV2View.mjs'
import { auditMeeting, savedInput, oldMeeting, withRawReplies, LEGACY_FLAGS,
  EMPTY_MATERIALS, FIRST_REPLY, REWRITE_REPLY, INVALID_REASON, REWRITE_REASON } from './reestimateAudit.fixture.mjs'
import { renderAuditComponent } from './reestimateAuditSsr.fixture.mjs'

const report = (f, options) => buildRoundtableV2Report(f.v2, f.meeting, options)
const live = (f, options) => buildRoundtableV2Live(f.v2, f.meeting, options)
const stage = (r, name, round) => r.tracks[name].find(item => item.title === `第 ${round} 轮再估`)
const records = (f, round) => round === 1 ? f.v2.finalAnswers : f.v2.secondFinalAnswers
const text = html => html.replace(/<[^>]*>/g, '')
const escape = value => value.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
  .replaceAll('"', '&quot;').replaceAll("'", '&#39;')

// Runtime contract: materials.load() invokes the injected loader and updates record/emptyText.
// The loader receives { meetingId, memberId, round } and returns endpoint data, without its envelope.
function materials(entry) {
  assert.ok(entry?.materials, 'each asked re-estimate needs a 看到的材料 entry')
  assert.equal(entry.materials.label, '看到的材料')
  assert.equal(typeof entry.materials.load, 'function')
  return entry.materials
}

test('report: each member and round loads its exact saved materials only on demand', async () => {
  const f = auditMeeting()
  const before = structuredClone(f)
  const requested = []
  const r = report(f, { loadReestimateInput: async key => {
    requested.push(key)
    return savedInput(key.memberId, key.round)
  } })
  assert.deepEqual(requested, [], 'building the report must not fetch large prompts')
  const entries = f.meeting.members.flatMap(member => [1, 2].map(round => ({
    member, round, entry: materials(stage(r, member.memberName, round))
  })))
  for (const { entry } of entries) assert.equal(entry.record ?? null, null)
  for (const [index, { member, round, entry }] of entries.entries()) {
    await entry.load()
    assert.equal(requested.length, index + 1, 'opening one entry must not fetch its neighbors')
    assert.deepEqual(requested[index], { meetingId: 601, memberId: member.id, round })
    assert.deepEqual(entry.record, savedInput(member.id, round), 'keep the exact system, prompt and summary')
    assert.equal(entry.emptyText || '', '')
    for (const waiting of entries.slice(index + 1)) assert.equal(waiting.entry.record ?? null, null)
  }
  assert.deepEqual(f, before, 'loading audit materials does not alter polled answers or facts')
})

for (const id of [100, 99]) {
  test(`report: old meeting ${id} shows the specified 未记录 text after loading`, async () => {
    const f = oldMeeting(id)
    let count = 0
    const r = report(f, { loadReestimateInput: async () => {
      count++
      return { recorded: false, message: '未记录' }
    } })
    const member = f.v2.finalAnswers.find(record => !record.skipped)
    const entry = materials(stage(r, member.memberName, 1))
    assert.equal(count, 0)
    assert.notEqual(entry.emptyText, EMPTY_MATERIALS, 'not loaded is not evidence that the record is absent')
    await entry.load()
    assert.equal(count, 1)
    assert.equal(entry.emptyText, EMPTY_MATERIALS)
    assert.ok(!entry.record?.prompt && !entry.record?.system, 'do not reconstruct prompts from the final view')
  })

  test(`legacy meeting ${id}: every audit flag retains its exact wording in report and live view`, () => {
    const f = oldMeeting(id)
    const before = structuredClone(f)
    assert.deepEqual(report(f).flags.map(flag => flag.text), LEGACY_FLAGS[id])
    assert.deepEqual(live(f).flags.map(flag => flag.text), LEGACY_FLAGS[id])
    assert.deepEqual(f, before)
  })
}

for (const round of [1, 2]) {
  test(`report: round ${round} fallback exposes both raw replies and rejection reasons`, () => {
    const f = auditMeeting()
    const record = withRawReplies(records(f, round)[0])
    record.fallback = true
    const entry = stage(report(f), '甲', round)
    assert.ok(entry.rawReplies, 'a fallback with stored text needs an 原始回复 entry')
    assert.equal(entry.rawReplies.label, '原始回复')
    assert.equal(entry.rawReplies.first, FIRST_REPLY)
    assert.equal(entry.rawReplies.rewrite, REWRITE_REPLY)
    assert.equal(entry.rawReplies.reason, INVALID_REASON)
    assert.equal(entry.rawReplies.rewriteReason, REWRITE_REASON)
    assert.doesNotMatch(entry.line, /回复没有保存|看不到他想改什么/)
  })

  test(`report: round ${round} fallback flag points to the track when raw replies are saved`, () => {
    const f = auditMeeting()
    withRawReplies(records(f, round)[0]).fallback = true
    const r = report(f)
    const flag = r.flags.find(item => item.member === '甲' && item.after === `r${round}`)
    assert.ok(flag)
    assert.match(flag.text, /作答无效.*沿用/)
    assert.match(flag.text, /议员轨迹/)
    assert.match(flag.text, /原始回复/)
    assert.doesNotMatch(flag.text, /回复没有保存|看不到他想改什么/)
    assert.deepEqual(live(f).flags, r.flags)
  })
}

test('report: permanently skipped blind answer exposes both raw replies without inventing an answer', () => {
  const f = auditMeeting()
  const skipped = withRawReplies(f.v2.answers[0])
  skipped.skipped = true
  delete skipped.answers
  f.v2.finalAnswers = [f.v2.finalAnswers[1]]
  f.v2.secondFinalAnswers = [f.v2.secondFinalAnswers[1]]
  const track = report(f).tracks['甲']
  const entry = track.find(item => item.rawReplies)
  assert.ok(entry, 'a skipped blind answer must retain its 原始回复 entry')
  assert.equal(entry.rawReplies.label, '原始回复')
  assert.equal(entry.rawReplies.first, FIRST_REPLY)
  assert.equal(entry.rawReplies.rewrite, REWRITE_REPLY)
  assert.equal(entry.rawReplies.reason, INVALID_REASON)
  assert.equal(entry.rawReplies.rewriteReason, REWRITE_REASON)
  assert.ok(track.every(item => !item.lines?.length), 'invalid raw text is not presented as an accepted answer')
})

test('report: a saved first reply without a rewrite still has an 原始回复 entry', () => {
  const f = auditMeeting()
  Object.assign(f.v2.finalAnswers[0], { fallback: true, reason: '重写模型未返回回复', rawReplies: { first: FIRST_REPLY } })
  const entry = stage(report(f), '甲', 1)
  assert.ok(entry.rawReplies)
  assert.equal(entry.rawReplies.label, '原始回复')
  assert.equal(entry.rawReplies.first, FIRST_REPLY)
  assert.equal(entry.rawReplies.rewrite ?? null, null, 'a missing rewrite must not copy or invent a reply')
  assert.equal(entry.rawReplies.reason, '重写模型未返回回复')
})

test('report: a model failure without a reply has no invented raw reply entry', () => {
  const f = auditMeeting()
  f.v2.answers[0] = { memberId: 21, memberName: '甲', skipped: true, reason: '模型调用失败，未返回回复' }
  f.v2.finalAnswers = []
  f.v2.secondFinalAnswers = []
  const track = report(f).tracks['甲']
  assert.ok(track.every(item => !item.rawReplies))
  assert.match(track.map(item => item.line || '').join('\n'), /未返回回复/)
})

for (const rawReplies of [undefined, {}]) {
  test(`report: fallback without stored reply text keeps the old warning (${rawReplies ? 'empty object' : 'absent'})`, () => {
    const f = auditMeeting()
    Object.assign(f.v2.finalAnswers[0], { fallback: true, rawReplies })
    const r = report(f)
    const flag = r.flags.find(item => item.member === '甲' && item.after === 'r1')
    assert.equal(flag.text, '甲的第 1 轮再估作答无效，沿用上一轮答案；他这一轮原本的回复没有保存，看不到他想改什么。')
    assert.ok(!stage(r, '甲', 1).rawReplies)
  })
}

test('live: every re-estimate event offers the same member/round-specific lazy materials entry', async () => {
  const f = auditMeeting()
  f.meeting.status = 1
  delete f.v2.result
  const before = structuredClone(f)
  const requests = []
  const l = live(f, { loadReestimateInput: async key => {
    requests.push(key)
    return savedInput(key.memberId, key.round)
  } })
  assert.deepEqual(requests, [])
  const events = l.events.filter(event => event.kind === 'reestimate')
  assert.equal(events.length, 4, 'second-round entries are available before the final summary')
  for (const event of events) {
    const round = event.phase === 'r1' ? 1 : 2
    const entry = materials(event)
    await entry.load()
    assert.deepEqual(requests.at(-1), { meetingId: 601, memberId: event.memberId, round })
    assert.deepEqual(entry.record, savedInput(event.memberId, round))
  }
  assert.equal(requests.length, 4)
  assert.ok(l.events.filter(event => event.kind !== 'reestimate').every(event => !event.materials))
  assert.deepEqual(f, before)
})

test('live: old re-estimate materials load to the same 未记录 explanation', async () => {
  const f = oldMeeting(100)
  const l = live(f, { loadReestimateInput: async () => ({ recorded: false, message: '未记录' }) })
  const event = l.events.find(item => item.kind === 'reestimate' && item.phase === 'r2')
  const entry = materials(event)
  await entry.load()
  assert.equal(entry.emptyText, EMPTY_MATERIALS)
  assert.ok(!entry.record?.prompt)
})

test('live: a fallback with saved raw replies no longer claims the reply was lost', () => {
  const f = auditMeeting()
  withRawReplies(f.v2.secondFinalAnswers[0]).fallback = true
  const event = live(f).events.find(item => item.phase === 'r2' && item.memberId === 21)
  assert.match(event.text, /无效.*沿用/)
  assert.doesNotMatch(event.text, /回复没有保存/)
})

// Supply the runtime contract directly so missing builder features cannot mask missing SFC rendering.
function renderProps(component, entry) {
  const f = auditMeeting()
  if (component === 'RoundtableV2Report') {
    const r = report(f)
    r.tracks = { 甲: [{ title: '第 1 轮再估', kind: 'stage', lines: [], ...entry }] }
    return { report: r, view: buildRoundtableV2View(f.v2, null), members: f.meeting.members }
  }
  const l = live(f)
  l.events = [{ kind: 'reestimate', actor: '甲', memberId: 21, model: 'test-model', phase: 'r1',
    tag: '匿名再估', text: '没有改变', ...entry }]
  return { live: l, members: f.meeting.members }
}

for (const component of ['RoundtableV2Report', 'RoundtableV2Live']) {
  test(`${component}: renders 看到的材料 without fetching while rendering`, async () => {
    let calls = 0
    const props = renderProps(component, { materials: { label: '看到的材料', record: null, emptyText: '',
      load: async () => { calls++ } } })
    const html = await renderAuditComponent(component, props)
    assert.equal(calls, 0)
    assert.match(text(html), /看到的材料/)
  })

  test(`${component}: loaded materials show a summary before the collapsed exact prompt`, async () => {
    const record = savedInput()
    const props = renderProps(component, { materials: { label: '看到的材料', record, emptyText: '', load: async () => record } })
    const html = await renderAuditComponent(component, props)
    const blocks = [...html.matchAll(/<details\b([^>]*)>((?:(?!<details\b)[\s\S])*?)<\/details>/g)]
    const full = blocks.find(match => match[2].includes('完整提示原文'))
    assert.ok(full, 'the full prompt must live in a collapsible details block')
    assert.doesNotMatch(full[1], /\bopen(?:\s|=|$)/, 'the full prompt starts collapsed')
    assert.ok(html.includes(escape(record.prompt)), 'the prompt is preserved and escaped as text')
    assert.ok(html.includes(escape(record.system)), 'the exact system message is also available')
    const materialsStart = html.indexOf('看到的材料')
    assert.ok(materialsStart >= 0 && materialsStart < full.index, 'materials summary precedes the full prompt')
    const beforePrompt = text(html.slice(materialsStart, full.index))
    assert.match(beforePrompt, /(?:3\s*条事实|事实[^。\n]{0,12}3)/)
    for (const label of ['F-3', '交锋', '红队', '用户']) assert.ok(beforePrompt.includes(label), label)
  })

  test(`${component}: renders the old-meeting materials explanation`, async () => {
    const html = await renderAuditComponent(component, renderProps(component, { materials: {
      label: '看到的材料', record: { recorded: false, message: '未记录' }, emptyText: EMPTY_MATERIALS, load: async () => {}
    } }))
    assert.ok(text(html).includes(EMPTY_MATERIALS))
    assert.ok(!html.includes('完整提示原文'))
  })
}

test('RoundtableV2Report: 原始回复 renders both replies literally with their reasons', async () => {
  const props = renderProps('RoundtableV2Report', { fallback: true, rawReplies: {
    label: '原始回复', first: FIRST_REPLY, rewrite: REWRITE_REPLY, reason: INVALID_REASON, rewriteReason: REWRITE_REASON
  } })
  const html = await renderAuditComponent('RoundtableV2Report', props)
  assert.match(text(html), /原始回复/)
  assert.ok(html.includes(escape(FIRST_REPLY)))
  assert.ok(html.includes(escape(REWRITE_REPLY)))
  assert.ok(text(html).includes(INVALID_REASON))
  assert.ok(text(html).includes(REWRITE_REASON))
  assert.ok(!html.includes('<script>原始文字</script>'), 'raw model text must not become executable markup')
})
