import assert from 'node:assert/strict'
import test from 'node:test'
import { buildRoundtableV2Live } from './liveView.mjs'
import { buildRoundtableV2View } from './roundtableV2View.mjs'
import { renderLive } from './cardGateSsr.fixture.mjs'

const reason = '问题卡待确认，确认后开始取证'
const originalCard = () => ({
  topic: '需求与盈利展望', horizon: '三个月', horizonTradingDays: 60, asOf: '2026-10-01',
  subQuestions: [
    { id: 'Q1', title: '盈利能力', options: [
      { id: 'A', label: '改善' }, { id: 'B', label: '下降' }, { id: 'C', label: '基本维持' }
    ] },
    { id: 'Q2', title: '订单需求', options: [{ id: 'A', label: '偏强' }, { id: 'B', label: '偏弱' }] },
    { id: 'Q3', title: '成本压力', options: [{ id: 'A', label: '减轻' }, { id: 'B', label: '加重' }] }
  ],
  evidenceQuestions: ['最新营收是多少？', '已签订单规模是多少？']
})
const pending = () => ({
  meeting: { id: 501, status: 5, workflow: { templateKey: 'roundtable-v2', blockedReason: reason }, members: [] },
  v2: { issueCard: originalCard(), cardGate: { enabled: true, pending: true }, facts: [], answers: [], research: [] }
})
const build = f => buildRoundtableV2Live(f.v2, f.meeting)
const text = event => [event.tag, event.text, event.detail || ''].join('\n')
const confirmedEvent = live => live.events.filter(event => text(event).includes('你确认了问题卡'))

test('pending gate follows the card immediately and reports 等你确认问题卡 without invented downstream work', () => {
  const f = pending()
  const before = structuredClone(f)
  const live = build(f)
  const gate = live.events.find(event => event.kind === 'gate')
  assert.ok(gate, 'a saved pending card needs a gate event')
  assert.equal(live.events.indexOf(gate), live.events.findIndex(event => event.kind === 'card') + 1)
  assert.equal(gate.phase, 'card')
  assert.equal(live.status.state, 'paused')
  assert.equal(live.status.label, '等你确认问题卡')
  assert.equal(live.status.reason, reason)
  assert.match(live.current, /确认.*问题卡|问题卡.*确认/)
  assert.equal(live.cardGate.pending, true)
  assert.deepEqual(live.cardGate.card, f.v2.issueCard, 'the structured editor receives the saved card')
  assert.equal(live.events.filter(event => event.kind === 'gate').length, 1)
  assert.ok(!live.events.some(event => ['search', 'plan', 'answer', 'summary'].includes(event.kind)))
  assert.equal(confirmedEvent(live).length, 0)
  assert.deepEqual(f, before, 'building the live view must not mutate the stored card or gate')
})

test('flag off preserves normal card-to-evidence flow and ordinary pause labels', () => {
  const f = pending()
  delete f.v2.cardGate
  f.meeting.status = 1
  f.v2.facts = [{ id: 'F-1', tier: 'F', question: '最新营收是多少？', statement: '营收改善' }]
  const live = build(f)
  assert.equal(live.status.state, 'running')
  assert.ok(!live.events.some(event => event.kind === 'gate'))
  assert.equal(confirmedEvent(live).length, 0)
  assert.deepEqual(live.events.slice(0, 2).map(event => event.kind), ['card', 'search'])

  f.meeting.status = 5
  f.meeting.workflow.blockedReason = '模型调用失败：甲'
  const paused = build(f)
  assert.notEqual(paused.status.label, '等你确认问题卡')
  assert.equal(paused.status.reason, '模型调用失败：甲')
  assert.ok(!paused.events.some(event => event.kind === 'gate'))
})

test('an enabled flag before card generation has no confirmation event or actions yet', () => {
  const f = pending()
  delete f.v2.issueCard
  f.v2.cardGate.pending = false
  f.meeting.status = 1
  f.meeting.workflow.blockedReason = null
  const live = build(f)
  assert.notEqual(live.status.label, '等你确认问题卡')
  assert.ok(!live.events.some(event => event.kind === 'gate'))
  assert.equal(confirmedEvent(live).length, 0)
  assert.ok(!live.cardGate?.pending)
})

for (const count of [0, 3, 8]) {
  test(`confirmation records ${count} changes after the card and before evidence, without offering the gate again`, () => {
    const f = pending()
    f.meeting.status = 1
    f.meeting.workflow.blockedReason = null
    f.v2.cardGate = { enabled: true, pending: false, confirmedAt: 1790812800000,
      originalCard: originalCard(), changeCount: count }
    f.v2.facts = [{ id: 'F-1', tier: 'F', question: '最新营收是多少？', statement: '营收改善' }]
    const live = build(f)
    const events = confirmedEvent(live)
    assert.equal(events.length, 1, 'one persisted confirmation produces one event')
    const event = events[0]
    assert.equal(event.actor, '你')
    assert.equal(event.phase, 'card')
    assert.match(text(event), new RegExp(`${count}\\s*处`))
    assert.equal(live.events.indexOf(event), live.events.findIndex(item => item.kind === 'card') + 1)
    assert.ok(live.events.indexOf(event) < live.events.findIndex(item => item.phase === 'base'))
    assert.ok(!live.events.some(item => item.kind === 'gate'))
    assert.notEqual(live.status.label, '等你确认问题卡')
    assert.equal(live.cardGate.pending, false)

    f.meeting.status = 5
    f.meeting.workflow.blockedReason = '审核搜索暂时不可用'
    const laterPause = build(f)
    assert.notEqual(laterPause.status.label, '等你确认问题卡')
    assert.equal(laterPause.status.reason, '审核搜索暂时不可用')
    assert.equal(confirmedEvent(laterPause).length, 1)
    assert.ok(!laterPause.events.some(item => item.kind === 'gate'))
  })
}

test('a new pending card after restart replaces the confirmation event with a fresh gate', () => {
  const f = pending()
  f.v2.issueCard.subQuestions[0].title = '重启后的盈利能力'
  const live = build(f)
  assert.equal(live.events.filter(event => event.kind === 'gate').length, 1)
  assert.equal(confirmedEvent(live).length, 0)
  assert.equal(live.status.label, '等你确认问题卡')
  assert.equal(live.cardGate.card.subQuestions[0].title, '重启后的盈利能力')
})

// Render a valid pending live model independently of the builder's red tests.
function gateProps(extra = {}, outcomeQuestion = null) {
  const f = pending()
  if (outcomeQuestion) f.v2.outcomeQuestion = outcomeQuestion
  const live = build(f)
  live.status = { state: 'paused', label: '等你确认问题卡', reason }
  live.current = '等你确认问题卡'
  live.cardGate = { ...f.v2.cardGate, card: f.v2.issueCard }
  live.events = [live.events.find(event => event.kind === 'card'), {
    kind: 'gate', actor: '等你确认', tag: '确认问题卡', phase: 'card', model: '',
    text: '确认问题卡后开始取证。'
  }]
  return { live, view: buildRoundtableV2View(f.v2, null), members: [], ...extra }
}

const visibleText = html => html.replace(/<[^>]+>/g, '')
const controls = html => [
  ...[...html.matchAll(/<input\b[^>]*\bvalue="([^"]*)"[^>]*>/g)].map(match => match[1]),
  ...[...html.matchAll(/<textarea\b[^>]*>([\s\S]*?)<\/textarea>/g)].map(match => match[1])
]

test('SSR gate shows both real actions and confirmation without edits emits a request', async () => {
  const requests = []
  const rendered = await renderLive(gateProps({ onConfirmCard: payload => requests.push(payload) }))
  assert.match(rendered.html, /确认，开始取证/)
  assert.match(rendered.html, /修改问题卡/)
  assert.match(visibleText(rendered.html), /等你确认问题卡/)
  const statusTag = rendered.html.match(/class="el-tag__content"[^>]*>([\s\S]*?)<\/span>/)?.[1]
  assert.equal(visibleText(statusTag || '').trim(), '等你确认问题卡')
  await rendered.click('确认，开始取证')
  assert.equal(requests.length, 1, 'the confirmation action reaches its parent')
  assert.ok(!requests[0]?.card, 'confirming unchanged lets the server use its saved card')
})

test('SSR 修改问题卡 opens structured fields and add/remove actions without editing the outcome question', async () => {
  const props = gateProps({}, { id: 'OUTCOME', title: '到期收益率结果题', kind: 'PROBABILITY',
    options: [{ id: 'A', label: '上涨区间' }, { id: 'B', label: '下跌区间' }] })
  const before = structuredClone(props.live.cardGate.card)
  const rendered = await renderLive(props)
  assert.match(visibleText(rendered.html), /到期收益率结果题/)
  const html = await rendered.click('修改问题卡')
  const values = controls(html)
  for (const question of originalCard().subQuestions) {
    assert.ok(values.includes(question.title), `missing title input: ${question.title}`)
    for (const option of question.options) assert.ok(values.includes(option.label), `missing option input: ${option.label}`)
  }
  for (const question of originalCard().evidenceQuestions) assert.ok(values.includes(question), `missing evidence input: ${question}`)
  assert.ok(!values.includes('到期收益率结果题'), 'the outcome question has no editable field')
  assert.ok(!values.includes('上涨区间'), 'outcome options have no editable field')
  assert.ok(!values.some(value => /"subQuestions"|"evidenceQuestions"/.test(value)), 'no raw JSON editor')
  const labels = rendered.buttons().map(button => button.text.trim())
  for (const action of [/添加子问题|新增子问题/, /删除子问题|移除子问题/, /添加选项|新增选项/,
    /删除选项|移除选项/, /添加取证题|新增取证题/, /删除取证题|移除取证题/, /保存并确认/]) {
    assert.ok(labels.some(label => action.test(label)), `missing editor action: ${action}`)
  }
  assert.deepEqual(props.live.cardGate.card, before, 'opening the editor must preserve the original for audit')
})

test('SSR editor preserves the server validation message and saves a structured card with confirmation', async () => {
  const error = '问题卡不合格：子问题 Q1 的选项必须是 2–4 个'
  const requests = []
  const props = gateProps({ cardGateError: error, onConfirmCard: payload => requests.push(payload) })
  const before = structuredClone(props.live.cardGate.card)
  const rendered = await renderLive(props)
  const html = await rendered.click('修改问题卡')
  assert.ok(visibleText(html).includes(error), 'show the exact server validation message')
  assert.ok(controls(html).includes('盈利能力'), 'validation failure keeps the draft editable')
  await rendered.click('保存并确认')
  assert.equal(requests.length, 1)
  assert.deepEqual(requests[0].card, before, 'save sends structured question and option data')
  assert.deepEqual(props.live.cardGate.card, before, 'the editor must not mutate the stored original')
})

test('SSR confirmed stream shows the audit count and removes both pending actions', async () => {
  const props = gateProps()
  props.live.status = { state: 'running', label: '进行中', reason: '' }
  props.live.current = '共享底稿取证'
  props.live.cardGate = { ...props.live.cardGate, pending: false, confirmedAt: 1790812800000, changeCount: 3 }
  props.live.events[1] = { kind: 'card-confirmed', actor: '你', tag: '确认问题卡', phase: 'card', model: '',
    text: '你确认了问题卡，修改了 3 处。' }
  const { html } = await renderLive(props)
  assert.match(visibleText(html), /你确认了问题卡.*3\s*处/)
  assert.doesNotMatch(html, /确认，开始取证|修改问题卡|保存并确认/)
})
