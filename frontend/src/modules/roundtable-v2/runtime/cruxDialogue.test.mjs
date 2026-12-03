import assert from 'node:assert/strict'
import test from 'node:test'
import { reviewedFixture, failureFixture, legacyFixture, redReplyFixture, deepFreeze, modelNames, observable, resolvingData } from './cruxPage.fixture.mjs'

const dialogue = async f => (await import('./cruxPageView.mjs')).buildCruxDialogue(f.v2, f.meeting, f.calls, { modelNames })
const member = (view, id) => view.channels.find(c => c.kind === 'member' && String(c.memberId) === String(id))
const displayText = m => [m.speaker, m.stageLabel, m.timeText, m.raw?.system, m.raw?.prompt, m.raw?.reply,
  m.raw?.notice, m.structuredText, ...(m.notices || [])].filter(Boolean).join('\n')
const noFields = text => assert.doesNotMatch(text, /\{|"targetId"|\b(?:authorId|reviewerMemberId|reviewerModel|problemType|responseReason|rawText|unexplainedOutcome)\b/)

test('member channels retain seat order and every own call in sequence order, including rewrites', async () => {
  const f = deepFreeze(reviewedFixture()), view = await dialogue(f)
  assert.deepEqual(view.channels.filter(c => c.kind === 'member').map(c => c.memberId), [41, 17, 93])
  for (const id of [41, 17, 93]) {
    const actual = member(view, id).messages.filter(m => m.callId != null)
    const expected = f.calls.filter(c => c.memberId === id).toSorted((a, b) => a.sequenceNumber - b.sequenceNumber)
    assert.deepEqual(actual.map(m => m.callId), expected.map(c => c.id))
    assert.deepEqual(actual.map(m => m.sequenceNumber), expected.map(c => c.sequenceNumber))
    assert.equal(new Set(actual.map(m => m.key)).size, actual.length)
  }
  const attempts = member(view, 93).messages.filter(m => /再估/.test(m.stageLabel) && m.callId != null)
  assert.equal(attempts.length, 2)
  assert.match(attempts[1].stageLabel, /重写/)
  assert.notEqual(attempts[0].raw.reply, attempts[1].raw.reply)
})

test('plain Chinese original prompts and replies preserve whitespace and citations; prompts start collapsed', async () => {
  const f = reviewedFixture()
  const call = f.calls.find(c => c.stage === 'crux-blind-answer' && c.memberId === 41)
  call.promptText = '请独立作答。\n\nF-1　L-3　G-2\n  不要把缺口当事实。\n'
  const view = await dialogue(f)
  const m = member(view, 41).messages.find(m => m.callId === call.id)
  assert.equal(m.raw.prompt, call.promptText)
  assert.equal(m.raw.system, call.systemText)
  assert.equal(m.raw.reply, call.rawReply)
  assert.deepEqual(m.original, { system: call.systemText, prompt: call.promptText, reply: call.rawReply })
  assert.equal(m.promptOpen, false)
  assert.equal(m.speaker, '宏观策略分析师')
  assert.equal(m.stageLabel, '盲答')
  assert.match(m.timeText, /10:01/)
})

test('structured responses preserve numbered stances, reasons and kept text instead of dumping objects', async () => {
  const f = reviewedFixture(), view = await dialogue(f)
  const call = f.calls.find(c => c.stage === 'crux-peer-response' && c.memberId === 41)
  const m = member(view, 41).messages.find(m => m.callId === call.id)
  assert.match(m.structuredText, /意见\s*1.*坚持/s)
  assert.match(m.structuredText, /意见\s*2.*部分承认/s)
  assert.match(m.structuredText, /保留.*美元区间预测/s)
  assert.match(m.structuredText, /L-3/)
  noFields(m.structuredText)
})

test('structured re-estimates show accepted influences with signed point changes, not fractions', async () => {
  const f = reviewedFixture(), view = await dialogue(f)
  const call = f.calls.find(c => c.stage === 'crux-peer-reestimate' && c.memberId === 41)
  const text = member(view, 41).messages.find(m => m.callId === call.id).structuredText
  assert.match(text, /影响\s*2/)
  assert.match(text, /跌10–31%\s*-3/)
  assert.match(text, /±10%以内\s*-6/)
  assert.match(text, /涨超31%\s*\+9/)
  assert.match(text, /百分点/)
  assert.match(text, /不重复调整/)
  assert.doesNotMatch(text, /影响\s*1(?:\D|$)/, 'insisted opinion 1 has no influence block')
})

test('a crux channel links critique, response and reply by author/reviewer/target and local numbering', async () => {
  const f = reviewedFixture(), view = await dialogue(f)
  const channels = view.channels.filter(c => c.kind === 'crux')
  assert.equal(channels.length, 1)
  const channel = channels[0]
  assert.equal(channel.targetId, 'M41-D1')
  assert.equal(channel.observable, observable)
  assert.equal(channel.authorPrediction, f.v2.cruxes[0].authorPrediction)
  assert.match(channel.reviewerPrediction, /至少100个基点/)
  assert.equal(channel.resolvingData, resolvingData)
  assert.deepEqual(channel.messages.map(m => m.stageLabel), ['同伴审查', '作者回应', '审查者答复'])
  assert.deepEqual(channel.messages.map(m => m.speaker), ['黄金需求研究员', '宏观策略分析师', '黄金需求研究员'])
  assert.match(channel.messages[0].structuredText, /不能排除同一窗口更快的降息路径/)
  assert.match(channel.messages[1].structuredText, /净降息不超过50个基点/)
  assert.match(channel.messages[2].structuredText, /仍坚持/)
  assert.doesNotMatch(channel.messages.map(m => m.structuredText).join('\n'), /季度吨数|接受作者对F-1的解释/,
    'other authors also have 答复 1 and 同事意见 1')
})

test('outcome-target cruxes render the author probability object as labelled percentages', async () => {
  const f = reviewedFixture()
  // The 2c outcome-crux fixture uses mutually exclusive C and E predictions.
  const crux = { ...f.v2.cruxes[0], targetId: 'M41-O', observable: '第130个交易日现货黄金收益率',
    authorPrediction: { E: 0, C: 1, B: 0, D: 0, A: 0 }, reviewerPrediction: '涨超31%的概率100%，其余四档为0%。' }
  f.v2.cruxes = [crux]
  f.v2.critiqueLedger[0] = { ...f.v2.critiqueLedger[0], ...crux }
  const response = f.v2.peerResponses.find(r => r.authorId === 41)
  response.opinions[0].targetId = 'M41-O'
  const reply = f.v2.peerReplies.find(r => r.authorId === 41)
  reply.opinions[0].targetId = 'M41-O'
  Object.assign(reply.items[0], { targetId: 'M41-O', observable: crux.observable, reviewerPrediction: crux.reviewerPrediction })
  reply.cruxes = [crux]
  const review = f.v2.peerReviews.find(r => r.authorId === 41 && r.reviewerMemberId === 17)
  Object.assign(review.items[0], { conclusion: '有问题', explanation: crux.explanation, problemType: crux.problemType })
  Object.assign(review.items[1], { conclusion: '没问题', problemType: null, explanation: 'F-1只界定起点。' })
  const view = await dialogue(f)
  const channel = view.channels.find(c => c.kind === 'crux')
  assert.match(channel.authorPrediction, /±10%以内\s*100(?:\.0)?%/)
  assert.match(channel.authorPrediction, /跌超31%\s*0(?:\.0)?%/)
  noFields(channel.authorPrediction)
})

test('external and red-team calls sharing Sonnet get separate channels and never become member calls', async () => {
  const f = reviewedFixture(), view = await dialogue(f)
  const external = view.channels.find(c => c.kind === 'external' && c.model === 'fixture-sonnet')
  const red = view.channels.find(c => c.kind === 'redTeam')
  assert.ok(external)
  assert.ok(red)
  assert.notEqual(external.key, red.key)
  assert.deepEqual(external.messages.filter(m => m.callId).map(m => m.callId), f.calls.filter(c => c.memberId === null && c.stage !== 'crux-peer-red-team')
    .toSorted((a, b) => a.sequenceNumber - b.sequenceNumber).map(c => c.id))
  assert.equal(red.messages.filter(m => m.callId).length, 1)
  assert.match(red.messages[0].stageLabel, /红队/)
  assert.match(red.messages[0].structuredText, /偏离/)
  assert.match(red.messages[0].structuredText, /居中/)
  assert.match(red.messages[0].structuredText, /共同判断 1/)
  assert.ok(view.channels.filter(c => c.kind === 'member').every(c => c.messages.every(m => !/Sonnet|红队审查员/.test(m.speaker))))
})

test('host/program channel explains the card, fact base and source checks, without invented human intervention', async () => {
  const view = await dialogue(reviewedFixture())
  const host = view.channels.find(c => c.kind === 'host')
  assert.ok(host)
  const text = host.messages.map(displayText).join('\n')
  for (const phrase of ['现货黄金未来半年走势', '事实底稿', 'F-1', 'L-3', 'G-2', '来源核对', '统计口径']) assert.ok(text.includes(phrase), phrase)
  assert.ok(host.messages.every(m => m.speaker && m.stageLabel && m.timeText))
  assert.doesNotMatch(text, /你补充了|人工插话已发送/)
  noFields(text)
})

test('a red-team reviewer reply stays in the red-team channel and connects to the right author', async () => {
  const view = await dialogue(redReplyFixture())
  const red = view.channels.find(c => c.kind === 'redTeam')
  const external = view.channels.find(c => c.kind === 'external' && c.model === 'fixture-sonnet')
  assert.ok(red.messages.some(m => m.callId === 5030 && /审查者答复/.test(m.stageLabel)))
  assert.ok(external.messages.every(m => m.callId !== 5030))
  const crux = view.channels.find(c => c.kind === 'crux' && c.targetId === 'M93-D1')
  assert.ok(crux)
  assert.match(crux.messages[0].speaker, /红队/)
  assert.equal(crux.messages[1].speaker, '贵金属交易员')
  assert.match(crux.messages[2].speaker, /红队/)
  assert.equal(crux.resolvingData, resolvingData)
})

test('failures and ceiling skips are readable in host and relevant participant channels without fake calls', async () => {
  const view = await dialogue(failureFixture())
  const host = view.channels.find(c => c.kind === 'host').messages.map(displayText).join('\n')
  for (const notice of ['401', '超出调用上限', '未回应', '未答复', '未说明理由']) assert.ok(host.includes(notice), notice)
  const external = view.channels.find(c => c.kind === 'external' && c.model === 'fixture-external-401')
  assert.match(external.messages.map(displayText).join('\n'), /401/)
  const failedCall = external.messages.find(m => m.callId === 5999)
  assert.equal(failedCall.timeText, '时间未记录')
  assert.ok(!failedCall.raw.reply, 'a provider failure has no invented model reply')
  const response = member(view, 17).messages.filter(m => /回应/.test(m.stageLabel))
  assert.ok(response.some(m => /超出调用上限/.test(displayText(m)) && m.callId == null))
  assert.match(member(view, 41).messages.map(displayText).join('\n'), /未说明理由/)
  assert.match(view.channels.find(c => c.kind === 'external' && c.model === 'fixture-sonnet').messages.map(displayText).join('\n'), /未答复/)
})

test('raw JSON research records stay intact off-screen but display Chinese prose with a conversion notice', async () => {
  const f = reviewedFixture()
  const call = { id: 4900, memberId: 41, model: 'fixture-astra', stage: 'research_plan', sequenceNumber: 0,
    status: 'ok', attempt: 1, parentCallId: null, gmtCreate: '2026-12-03T09:59:00+08:00',
    systemText: '请列出需要查证的问题。', promptText: '请阅读底稿。\n{"targetId":"M41-D1","factIds":["F-1","L-3","G-2"]}',
    rawReply: '{"questions":["实际利率路径能否核实？"]}' }
  f.calls.push(call)
  const view = await dialogue(f)
  const m = member(view, 41).messages.find(m => m.callId === 4900)
  assert.deepEqual(m.original, { system: call.systemText, prompt: call.promptText, reply: call.rawReply })
  noFields(displayText(m))
  assert.match(m.raw.notice, /中文|转写/)
  assert.match(m.raw.reply, /实际利率路径能否核实/)
  for (const fact of ['F-1', 'L-3', 'G-2']) assert.ok(m.raw.prompt.includes(fact))
})

test('no raw JSON or field names leak through any ordinary rendered message, including failed parse attempts', async () => {
  const view = await dialogue(reviewedFixture())
  for (const channel of view.channels) for (const message of channel.messages) {
    noFields(displayText(message))
    assert.ok(message.speaker && message.stageLabel && message.timeText)
    assert.match(message.stageLabel, /[\u4e00-\u9fff]/u)
    assert.doesNotMatch(message.stageLabel, /crux-peer-|crux-blind-/)
  }
  const failed = member(view, 93).messages.filter(m => /再估/.test(m.stageLabel))
  assert.ok(failed.some(m => /不合格|未解析|沿用盲答/.test(m.structuredText)))
})

test('a missing call history has an honest notice and still exposes the legacy parsed blind answers', async () => {
  const view = await dialogue(legacyFixture())
  assert.equal(view.channels.filter(c => c.kind === 'member').length, 3)
  assert.equal(view.channels.filter(c => c.kind === 'crux').length, 0)
  const text = view.channels.flatMap(c => c.messages).map(displayText).join('\n')
  assert.match(text, /未记录.*原文|原文.*未记录|没有.*调用记录/)
  assert.match(text, /盲答/)
  assert.match(text, /±10%以内/)
  assert.ok(view.channels.flatMap(c => c.messages).every(m => m.callId == null))
})

test('channel and connector identities survive API reordering and numeric-string member ids', async () => {
  const f = reviewedFixture(), before = await dialogue(f)
  f.calls.reverse(); f.v2.peerReviews.reverse(); f.v2.peerReplies.reverse(); f.v2.critiqueLedger.reverse()
  f.meeting.members.forEach(m => { m.id = String(m.id) })
  const after = await dialogue(f)
  assert.deepEqual(after.channels.map(c => c.key), before.channels.map(c => c.key))
  for (const id of [41, 17, 93]) {
    assert.deepEqual(member(after, id).messages.filter(m => m.callId).map(m => m.callId), member(before, id).messages.filter(m => m.callId).map(m => m.callId))
  }
})

test('stored shadow vote calls stay in the member archive with a Chinese label and no vote-derived conclusion', async () => {
  const f = reviewedFixture()
  f.calls.push({ id: 4901, memberId: 41, model: 'fixture-astra', stage: 'shadow-card-vote', sequenceNumber: 0,
    status: 'ok', attempt: 1, parentCallId: null, gmtCreate: '2026-12-03T10:04:00+08:00',
    systemText: '只存档，不参与讨论。', promptText: '请对问题卡投影子票。',
    rawReply: '【Q1】A\n理由：影子票私有理由，不作为结论依据。' })
  const view = await dialogue(f)
  const m = member(view, 41).messages.find(m => m.callId === 4901)
  assert.match(m.stageLabel, /影子投票/)
  assert.equal(m.raw.reply, f.calls.at(-1).rawReply)
  assert.match(m.structuredText, /存档/)
  assert.match(m.structuredText, /不参与/)
  assert.doesNotMatch(m.structuredText, /经审查成立|多数通过|全票通过/)
})
