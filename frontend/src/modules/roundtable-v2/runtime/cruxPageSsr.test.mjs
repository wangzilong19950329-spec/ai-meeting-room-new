import assert from 'node:assert/strict'
import test from 'node:test'
import { h } from 'vue'
import { reviewedFixture, failureFixture, legacyFixture, cardFixture, modelNames, observable, resolvingData } from './cruxPage.fixture.mjs'
import { renderCruxPage, legacyReportComponent, visibleText } from './cruxPageSsr.fixture.mjs'
import { buildRoundtableV2View } from './roundtableV2View.mjs'
import { buildRoundtableV2Report } from './reportView.mjs'
import { buildRejectedLedger } from './rejectedLedger.mjs'
import { renderAuditComponent } from './reestimateAuditSsr.fixture.mjs'

const props = f => ({ v2: f.v2, meeting: f.meeting, modelCalls: f.calls || [], modelNames })
const noJson = html => assert.doesNotMatch(visibleText(html), /\{|"targetId"|reviewerMemberId|responseReason|unexplainedOutcome|crux-peer-/)

test('SSR overview renders the seven stages, labelled arrows, crux connector and dual result row', async () => {
  const { html } = await renderCruxPage(props(reviewedFixture()))
  const text = visibleText(html)
  for (const phrase of ['泳道总览', '原文对话', '研究', '盲答', '同伴审查', '作者回应', '审查者答复', '再估', '结果',
    '宏观策略分析师', '黄金需求研究员', '贵金属交易员', 'Sonnet', '红队', '跳步或跨期限', '最终分歧', '经审查修正',
    '盲答合并', '最终合并', '39.7%', '37.0%', '-0.0393', '0.3500', '越低越好', '美联储', '2027-06-10']) {
    assert.ok(text.includes(phrase), phrase)
  }
  assert.match(html, /(?:<svg\b|role="img")/, 'connectors need an actual visual element, not just a list')
  assert.match(html, /(?:aria-label|<title)[^>]*[\s\S]*?黄金需求研究员/, 'connector endpoints also have a readable label')
  noJson(html)
})

test('SSR each member collapses independently and reopens without losing the result or other lanes', async () => {
  const f = reviewedFixture(), rendered = await renderCruxPage(props(f))
  const ownClaim = f.v2.answers.find(a => a.memberId === 41).drivers[1].claim
  const otherClaim = f.v2.answers.find(a => a.memberId === 17).drivers[1].claim
  assert.ok(visibleText(rendered.html).includes(ownClaim))
  const closed = await rendered.click('折叠宏观策略分析师')
  assert.ok(!visibleText(closed).includes(ownClaim))
  assert.ok(visibleText(closed).includes(otherClaim))
  assert.match(visibleText(closed), /最终合并/)
  assert.ok(rendered.buttons().some(b => b.label === '展开宏观策略分析师'))
  const reopened = await rendered.click('展开宏观策略分析师')
  assert.ok(visibleText(reopened).includes(ownClaim))
})

test('SSR raw view has working channel and raw/structured switches and individually collapsed prompts', async () => {
  const f = reviewedFixture()
  const first = f.calls.find(c => c.stage === 'crux-blind-answer' && c.memberId === 41)
  first.promptText = '提示词独有标记：F-1起点、L-3线索、G-2缺口。'
  const rendered = await renderCruxPage(props(f))
  let html = await rendered.click('原文对话')
  assert.match(html, /aria-label="频道"/)
  assert.match(visibleText(html), /结构化/)
  assert.ok(visibleText(html).includes('【结果题】'))
  assert.ok(!visibleText(html).includes('提示词独有标记'))
  html = await rendered.click('展开提示词', 0)
  assert.ok(visibleText(html).includes(first.promptText))
  const remaining = rendered.buttons().filter(b => b.label === '展开提示词')
  assert.ok(remaining.length > 0, 'opening one prompt does not open every prompt')
  html = await rendered.click('结构化')
  assert.match(visibleText(html), /部分承认/)
  assert.match(visibleText(html), /保留/)
  noJson(html)
  html = await rendered.click('黄金需求研究员')
  assert.match(visibleText(html), /ETF预计继续净吸纳/)
  html = await rendered.click('泳道总览')
  assert.match(visibleText(html), /盲答合并/)
})

test('SSR raw mode escapes model text and never renders JSON, even after expanding the prompt', async () => {
  const f = reviewedFixture()
  const first = f.calls.find(c => c.stage === 'crux-blind-answer' && c.memberId === 41)
  first.promptText = '核对F-1、L-3、G-2。\n{"targetId":"M41-D1"}'
  first.rawReply += '\n原文引用：<img src=x onerror="alert(1)">'
  const rendered = await renderCruxPage(props(f))
  let html = await rendered.click('原文对话')
  assert.ok(!html.includes('<img src=x'), 'model output is text, never executable markup')
  assert.match(html, /&lt;img/)
  html = await rendered.click('展开提示词', 0)
  noJson(html)
  assert.match(visibleText(html), /中文|转写/)
  for (const id of ['F-1', 'L-3', 'G-2']) assert.ok(visibleText(html).includes(id))
})

test('SSR composer is visibly reserved for later intervention, with disabled input and send action', async () => {
  const rendered = await renderCruxPage(props(reviewedFixture()))
  const html = await rendered.click('原文对话')
  assert.match(html, /人工插话[\s\S]*(?:以后开放|暂未开放|后续开放)/)
  const controls = [...html.matchAll(/<(?:input|textarea)\b[^>]*>/g)].map(m => m[0])
  assert.ok(controls.some(control => /人工插话/.test(control) && /\bdisabled\b/.test(control)))
  const send = rendered.buttons().find(b => b.text.trim() === '发送')
  assert.ok(send && send.disabled !== undefined && send.disabled !== false)
  assert.ok(!rendered.buttons().some(b => /继续讨论|要求重答|立即介入/.test(b.text) && !b.disabled))
})

test('SSR selecting a crux channel reveals both predictions and the resolving data in conversation order', async () => {
  const rendered = await renderCruxPage(props(reviewedFixture()))
  await rendered.click('原文对话')
  const button = rendered.buttons().find(b => b.text.includes(observable))
  assert.ok(button, 'the crux channel is named for its observable quantity')
  const html = await rendered.click(button.label)
  const text = visibleText(html)
  assert.match(text, /不超过50个基点/)
  assert.match(text, /至少100个基点/)
  assert.ok(text.includes(resolvingData))
  const positions = ['同伴审查', '作者回应', '审查者答复'].map(label => text.indexOf(label))
  assert.ok(positions[0] >= 0 && positions[1] > positions[0] && positions[2] > positions[1])
  noJson(html)
})

test('SSR host channel renders failure notices and ceiling skips without exposing program fields', async () => {
  const rendered = await renderCruxPage(props(failureFixture()))
  await rendered.click('原文对话')
  const html = await rendered.click('主持／程序')
  for (const text of ['401', '超出调用上限', '未回应', '未答复', '未说明理由']) assert.ok(visibleText(html).includes(text), text)
  noJson(html)
})

test('SSR a completed pre-peer crux meeting still offers both views with honest missing-history notices', async () => {
  const rendered = await renderCruxPage(props(legacyFixture()))
  assert.match(visibleText(rendered.html), /现货黄金未来半年走势/)
  assert.doesNotMatch(visibleText(rendered.html), /未答复|未回应|0\.0000/)
  const html = await rendered.click('原文对话')
  assert.match(visibleText(html), /未记录.*原文|原文.*未记录|没有.*调用记录/)
  assert.match(visibleText(html), /±10%以内/)
  noJson(html)
})

test('SSR CARD delegates to the current report unchanged and does not evaluate peer sections', async () => {
  const f = cardFixture()
  const legacyProps = { report: buildRoundtableV2Report(f.v2, f.meeting, { modelNames }),
    view: buildRoundtableV2View(f.v2, null), ledger: buildRejectedLedger(f.v2), members: f.meeting.members }
  const expected = await renderAuditComponent('RoundtableV2Report', legacyProps)
  const Report = await legacyReportComponent()
  const original = f.v2
  f.v2 = new Proxy(original, { get(target, key) {
    if (['peerReviews', 'peerResponses', 'peerReplies', 'critiqueLedger'].includes(key)) throw new Error(`CARD accessed ${key}`)
    return target[key]
  } })
  const rendered = await renderCruxPage(props(f), () => h(Report, legacyProps))
  assert.equal(visibleText(rendered.html), visibleText(expected))
  assert.doesNotMatch(visibleText(rendered.html), /泳道总览|原文对话|人工插话（以后开放）/)
})
