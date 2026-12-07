import assert from 'node:assert/strict'
import test from 'node:test'
import { reviewedFixture, failureFixture, legacyFixture, cardFixture, deepFreeze, modelNames, observable, resolvingData, partialKept } from './cruxPage.fixture.mjs'

const api = () => import('./cruxPageView.mjs')
const overview = async f => (await api()).buildCruxOverview(f.v2, f.meeting, { modelNames })
const member = (view, id) => view.lanes.find(lane => lane.kind === 'member' && String(lane.memberId) === String(id))
const cell = (lane, stage) => lane.cells.find(item => item.stage === stage)
const cellText = item => [item.summary, ...(item.details || []), ...(item.notices || [])].join('\n')
const noFields = text => assert.doesNotMatch(text, /\{|"targetId"|\b(?:authorId|reviewerMemberId|reviewerModel|problemType|responseReason|unexplainedOutcome|blindMaxCumulativeGapPp)\b/)

test('lanes preserve member order and all seven Chinese stage rows without mutating API records', async () => {
  const f = deepFreeze(reviewedFixture())
  const view = await overview(f)
  assert.deepEqual(view.lanes.filter(lane => lane.kind === 'member').map(lane => [lane.memberId, lane.name]), [
    [41, '宏观策略分析师'], [17, '黄金需求研究员'], [93, '贵金属交易员']
  ])
  assert.deepEqual(view.stages.map(stage => [stage.key, stage.label]), [
    ['research', '研究'], ['blind', '盲答'], ['review', '同伴审查'], ['response', '作者回应'],
    ['reply', '审查者答复'], ['reestimate', '再估'], ['result', '结果']
  ])
  for (const lane of view.lanes.filter(l => l.kind === 'member')) {
    assert.deepEqual(lane.cells.map(item => item.stage), view.stages.map(stage => stage.key))
    assert.ok(lane.cells.every(item => item.summary && /[\u4e00-\u9fff]/u.test(item.summary)))
  }
})

test('research and blind cells show facts, driver reasoning and probabilities in human language', async () => {
  const view = await overview(reviewedFixture())
  const lane = member(view, 41)
  assert.match(cellText(cell(lane, 'research')), /3\s*题/)
  for (const id of ['F-1', 'L-3', 'G-2']) assert.ok(cellText(cell(lane, 'research')).includes(id))
  const blind = cellText(cell(lane, 'blind'))
  for (const text of ['通胀与内需韧性', '我的预测', '不超过50个基点', '跌超31%', '4%', '40%']) assert.ok(blind.includes(text), text)
  noFields(blind)
})

test('response summary counts received opinions including red-team critiques and keeps partial concessions', async () => {
  const view = await overview(reviewedFixture())
  const response = cell(member(view, 41), 'response')
  assert.match(response.summary, /收到\s*5\s*条意见/)
  assert.match(response.summary, /承认\s*3.*部分承认\s*1.*坚持\s*1/)
  assert.ok(cellText(response).includes(partialKept))
  assert.ok(cellText(response).includes('L-3'))
})

test('Sonnet external review and red-team roles remain distinct from members even with the same model', async () => {
  const view = await overview(reviewedFixture())
  const external = view.lanes.filter(lane => lane.kind === 'external')
  const red = view.lanes.filter(lane => lane.kind === 'redTeam')
  assert.equal(external.length, 1)
  assert.equal(red.length, 1)
  assert.match(external[0].name, /Sonnet.*外审|外审.*Sonnet/)
  assert.match(red[0].name, /红队/)
  assert.notEqual(external[0].key, red[0].key)
  for (const lane of [...external, ...red]) {
    assert.ok(!lane.memberId)
    assert.ok(!lane.cells.some(item => ['blind', 'reestimate'].includes(item.stage) && /已作答|已再估/.test(item.summary)))
  }
  assert.match(cellText(cell(red[0], 'review')), /偏离/)
  assert.match(cellText(cell(red[0], 'review')), /居中/)
  assert.match(cellText(cell(red[0], 'review')), /共同判断 1/)
})

test('each critique has a directed reviewer-to-target arrow without merging the two red-team outcome blocks', async () => {
  const view = await overview(reviewedFixture())
  assert.equal(view.arrows.length, 13)
  assert.equal(new Set(view.arrows.map(a => a.key)).size, 13)
  const arrow = view.arrows.find(a => a.targetId === 'M41-D1')
  assert.equal(arrow.from, member(view, 17).key)
  assert.equal(arrow.to, member(view, 41).key)
  assert.match(arrow.label, /跳步或跨期限/)
  assert.match(arrow.label, /坚持/)
  const outcome = view.arrows.filter(a => a.targetId === 'M41-O')
  assert.deepEqual(outcome.map(a => a.blockName).sort(), ['结果题-偏离', '结果题-居中'])
  assert.ok(outcome.every(a => a.sourceLabel === '红队' && a.from === view.lanes.find(l => l.kind === 'redTeam').key))
  assert.equal(view.arrows.find(a => a.targetId === 'M93-D3').from, view.lanes.find(l => l.kind === 'external').key)
})

test('only stored prediction cruxes become connectors above the reply row with both predictions and resolving data', async () => {
  const f = reviewedFixture(), view = await overview(f)
  assert.equal(view.cruxConnectors.length, 1, 'source checks and reasoning disagreements are not cruxes')
  const c = view.cruxConnectors[0]
  assert.equal(c.stage, 'reply')
  assert.equal(c.from, member(view, 17).key)
  assert.equal(c.to, member(view, 41).key)
  assert.equal(c.targetId, 'M41-D1')
  assert.equal(c.observable, observable)
  assert.equal(c.authorPrediction, f.v2.cruxes[0].authorPrediction)
  assert.match(c.reviewerPrediction, /至少100个基点/)
  assert.equal(c.resolvingData, resolvingData)
  assert.equal(view.sourceChecks.length, 1)
  assert.match(view.sourceChecks[0].text, /事实口径|来源核对/)
})

test('the result displays both stored pools in option order and keeps percentage-point gaps distinct', async () => {
  const f = reviewedFixture()
  f.v2.result.blindOutcome.options.reverse()
  f.v2.result.finalOutcome.options.reverse()
  const result = (await overview(f)).result
  assert.deepEqual(result.blind.bars.map(b => [b.id, b.text]), [
    ['A', '4.0%'], ['B', '23.3%'], ['C', '39.7%'], ['D', '27.7%'], ['E', '5.3%']
  ])
  assert.deepEqual(result.final.bars.map(b => [b.id, b.text]), [
    ['A', '4.0%'], ['B', '21.3%'], ['C', '37.0%'], ['D', '27.7%'], ['E', '10.0%']
  ])
  assert.equal(result.blind.bars[2].label, '±10%以内')
  assert.match(result.blind.gapText, /1(?:\.0)?\s*(?:个)?百分点/)
  assert.match(result.final.gapText, /9(?:\.0)?\s*(?:个)?百分点/)
  assert.doesNotMatch([result.blind.gapText, result.final.gapText].join(' '), /触发|暂停|质询/)
})

test('judged results expose both pooled scores, baselines, deliberation effect and member final sources', async () => {
  const scores = (await overview(reviewedFixture())).result.scores
  assert.equal(scores.blindRpsText, '0.3554')
  assert.equal(scores.finalRpsText, '0.3161')
  assert.equal(scores.blindBrierText, '1.1862')
  assert.equal(scores.finalBrierText, '1.0706')
  assert.equal(scores.effectText, '-0.0393')
  assert.match(scores.effectLabel, /改善|降低/)
  assert.equal(scores.historyRpsText, '0.3500')
  assert.equal(scores.randomWalkRpsText, '0.3611')
  assert.equal(scores.uniformRpsText, '0.3000')
  const third = scores.members.find(m => m.memberId === 93)
  assert.equal(third.finalSource, '盲答')
  assert.equal(third.rpsText, '0.3579')
  assert.equal(third.blindRpsText, '0.3579')
  assert.equal(third.brierText, '1.1922')
  assert.equal(third.blindBrierText, '1.1922')
  assert.equal(scores.members.find(m => m.memberId === 41).finalSource, '再估')
})

for (const [effect, label] of [[.0174, /变差|变差了|增加|升高/], [0, /不变|持平/]]) {
  test(`deliberation effect ${effect} is displayed with its actual direction, not always as improvement`, async () => {
    const f = reviewedFixture()
    f.v2.outcomeJudgement.deliberationEffect = effect
    const scores = (await overview(f)).result.scores
    assert.equal(scores.effectText, effect > 0 ? '+0.0174' : '0.0000')
    assert.match(scores.effectLabel, label)
  })
}

test('before maturity no zero scores are invented; a missing history baseline is a readable notice', async () => {
  const f = reviewedFixture()
  f.v2.outcomeJudgement = { status: 'NOT_DUE', elapsedTradingDays: 20, horizonTradingDays: 130 }
  assert.equal((await overview(f)).result.scores, null)
  f.v2.outcomeJudgement = reviewedFixture().v2.outcomeJudgement
  delete f.v2.outcomeJudgement.history
  f.v2.outcomeJudgement.historyUnavailable = '建题时未记录历史分布，无法计算历史基准'
  const scores = (await overview(f)).result.scores
  assert.equal(scores.historyRpsText, '')
  assert.ok(scores.notices.includes('建题时未记录历史分布，无法计算历史基准'))
})

test('target classes come from the ledger projection, never unanimous shadow votes', async () => {
  const result = (await overview(reviewedFixture())).result
  const classification = id => result.classes.find(item => item.targetId === id).label
  assert.equal(classification('M41-D1'), '最终分歧')
  assert.equal(classification('M41-D2'), '经审查修正')
  assert.equal(classification('M93-D3'), '经审查成立', 'withdrawal clears this critique')
  assert.equal(result.classes.length, 15)
  assert.doesNotMatch(result.classes.map(item => item.label).join(' '), /一致通过|全票|3:0/)
})

test('failed responses, reply skips, external 401 and unexplained re-estimates appear in their own lanes', async () => {
  const view = await overview(failureFixture())
  const external = view.lanes.find(l => l.kind === 'external' && l.model === 'fixture-external-401')
  assert.match(cellText(cell(external, 'review')), /401/)
  assert.match(cellText(cell(member(view, 17), 'response')), /超出调用上限/)
  assert.match(cellText(cell(member(view, 17), 'response')), /未回应/)
  assert.match(cellText(cell(member(view, 17), 'reestimate')), /沿用盲答/)
  assert.match(cellText(cell(member(view, 41), 'reestimate')), /未说明理由/)
  assert.match(cellText(cell(view.lanes.find(l => l.kind === 'external' && l.model === 'fixture-sonnet'), 'reply')), /未答复/)
  assert.equal(view.result.classes.find(c => c.targetId === 'M17-D3').label, '未回应')
  assert.equal(view.result.classes.find(c => c.targetId === 'M93-D3').label, '最终分歧')
  assert.doesNotMatch(cellText(cell(member(view, 93), 'response')), /401|未回应/)
})

test('a legacy crux result has no fabricated peer successes, replies, cruxes or final-versus-blind comparison', async () => {
  const view = await overview(legacyFixture())
  assert.equal(view.lanes.filter(l => l.kind === 'member').length, 3)
  assert.deepEqual(view.arrows, [])
  assert.deepEqual(view.cruxConnectors, [])
  assert.equal(view.result.blind, null)
  assert.ok(view.result.final.bars.length)
  assert.deepEqual(view.result.classes, [])
  assert.equal(view.result.scores, null)
  assert.doesNotMatch(view.lanes.flatMap(l => l.cells.filter(c => ['review', 'response', 'reply'].includes(c.stage)).map(cellText)).join('\n'), /已通过|未回应|未答复|经审查成立/)
})

test('CARD and not-yet-identifiable data bypass crux builders without reading peer records', async () => {
  const { buildCruxOverview, buildCruxDialogue, isCruxView } = await api()
  const f = cardFixture()
  for (const key of ['peerReviews', 'peerResponses', 'peerReplies', 'critiqueLedger']) Object.defineProperty(f.v2, key, {
    get() { throw new Error(`CARD must not read ${key}`) }
  })
  assert.equal(isCruxView(f.v2), false)
  assert.equal(buildCruxOverview(f.v2, f.meeting), null)
  assert.equal(buildCruxDialogue(f.v2, f.meeting, []), null)
  assert.equal(isCruxView(null), false)
  assert.equal(buildCruxOverview(null, f.meeting), null)
  assert.equal(isCruxView(legacyFixture().v2), true, 'detect actual CRUX result fields without invented discussionMode')
})

test('all overview display prose is Chinese and keeps fact identifiers without leaking serialized records', async () => {
  const view = await overview(reviewedFixture())
  for (const lane of view.lanes) for (const item of lane.cells) noFields(cellText(item))
  for (const arrow of view.arrows) noFields(arrow.label)
  for (const c of view.cruxConnectors) noFields([c.observable, c.authorPrediction, c.reviewerPrediction, c.resolvingData].join('\n'))
})

test('no-opinion checkpoints show blind reuse and an unset red team is not presented as a failure', async () => {
  const f = reviewedFixture()
  f.v2.redTeam = { model: '', failed: false, reason: '未设红队', blocks: [] }
  f.v2.peerReviews.forEach(r => {
    r.items.forEach(i => { i.conclusion = '没问题'; i.problemType = null; i.explanation = 'F-1只确定起点，没有发现问题。' })
    r.rawText = r.items.map(i => `【审查 ${i.targetId}】结论：没问题\n说明：${i.explanation}`).join('\n\n')
  })
  for (const key of ['peerResponses', 'peerReplies', 'critiqueLedger', 'cruxes', 'sourceChecks']) f.v2[key] = []
  f.v2.peerReestimates = f.v2.answers.map(a => ({ authorId: a.memberId, reason: '无意见，沿用盲答', answers: a.answers, influences: [] }))
  f.v2.targetClasses.forEach(c => { c.classification = '经审查成立' })
  f.v2.result.outcome = structuredClone(f.v2.result.blindOutcome)
  f.v2.result.finalOutcome = structuredClone(f.v2.result.blindOutcome)
  f.v2.result.finalMaxCumulativeGapPp = f.v2.result.blindMaxCumulativeGapPp
  delete f.v2.outcomeJudgement
  const view = await overview(f)
  assert.ok(view.notices.includes('未设红队'))
  assert.match(cellText(cell(member(view, 41), 'reestimate')), /无意见，沿用盲答/)
  assert.doesNotMatch(cellText(cell(member(view, 41), 'response')), /未回应|失败/)
  assert.deepEqual(view.arrows, [])
})

test('a ceiling-skipped review stays unreviewed instead of being promoted by an empty list of complaints', async () => {
  const f = reviewedFixture()
  f.v2.peerReviews = [{ authorId: 93, reviewerMemberId: 41, reviewerModel: 'fixture-astra', failed: true,
    stage: 'crux-peer-review', reason: '超出调用上限', items: [] }]
  f.v2.redTeam = { model: '', failed: false, reason: '未设红队', blocks: [] }
  for (const key of ['peerResponses', 'peerReplies', 'peerReestimates', 'critiqueLedger', 'cruxes', 'sourceChecks']) f.v2[key] = []
  f.v2.targetClasses.forEach(c => { c.classification = '未审' })
  const view = await overview(f)
  assert.match(cellText(cell(member(view, 41), 'review')), /超出调用上限/)
  assert.ok(view.result.classes.every(c => c.label === '未审'))
  assert.deepEqual(view.arrows, [])
})

const laneKeyOf = o => o.reviewerMemberId != null ? `member:${o.reviewerMemberId}` : `${o.source === '红队' ? 'redTeam' : 'external'}:${o.reviewerModel}`
const reviewerLanes = (view, f) => view.lanes.filter(lane => f.v2.peerResponses.some(r => r.opinions.some(o => laneKeyOf(o) === lane.key)))
const laneStances = (f, lane) => f.v2.peerResponses.flatMap(r => r.opinions.filter(o => laneKeyOf(o) === lane.key)
  .map(o => r.items.find(i => String(i.number) === String(o.number))?.response))

test('a reviewer whose critiques the authors all fully conceded shows that no reply was needed instead of a missing stage', async () => {
  const f = reviewedFixture()
  for (const r of f.v2.peerResponses) for (const item of r.items) if (['坚持', '部分承认'].includes(item.response)) item.response = '承认'
  f.v2.peerReplies = []
  const view = await overview(f)
  const reviewers = reviewerLanes(view, f)
  assert.ok(reviewers.some(lane => lane.kind === 'member') && reviewers.some(lane => lane.kind !== 'member'))
  for (const lane of reviewers) {
    assert.equal(cell(lane, 'reply').summary, '无需答复：作者全部承认了意见', lane.key)
  }
})

// Meeting 110 ran before partial concessions went back to the reviewer; its page must say so, not "no reply needed".
test('an older meeting that sent only insisted critiques says its partial concessions were not sent for reply', async () => {
  const f = reviewedFixture()
  for (const r of f.v2.peerResponses) for (const item of r.items) if (item.response === '坚持') item.response = '承认'
  f.v2.peerReplies = []
  const view = await overview(f)
  const partial = reviewerLanes(view, f).filter(lane => laneStances(f, lane).includes('部分承认'))
  assert.ok(partial.length > 0, 'fixture has a partly conceded critique')
  for (const lane of partial) {
    assert.equal(cell(lane, 'reply').summary, '未送答复：这场会议只把坚持的意见送审查者答复，部分承认的没有送', lane.key)
  }
})

test('a meeting that sends partial concessions for reply shows a missing reply as missing, never as not needed', async () => {
  const f = reviewedFixture()
  for (const r of f.v2.peerResponses) {
    r.replyStances = ['坚持', '部分承认']
    for (const item of r.items) if (item.response === '坚持') item.response = '承认'
  }
  f.v2.peerReplies = []
  const view = await overview(f)
  const partial = reviewerLanes(view, f).filter(lane => laneStances(f, lane).includes('部分承认'))
  assert.ok(partial.length > 0)
  for (const lane of partial) assert.doesNotMatch(cell(lane, 'reply').summary, /无需答复|未送答复/, lane.key)
})

test('a partial concession whose reviewer withdrew is labelled as the retained part standing', async () => {
  const f = reviewedFixture()
  const row = f.v2.critiqueLedger.find(r => r.response === '部分承认')
  row.reply = '撤回'
  row.replyReason = 'F-1 只确定起点，保留部分站得住。'
  const view = await overview(f)
  const arrow = view.arrows.find(a => a.targetId === row.targetId && a.label.includes('部分承认'))
  assert.match(arrow.label, /部分承认 · 保留部分成立/)
  assert.doesNotMatch(arrow.label, /撤回/)
})

test('a reviewer whose insisted critique has no reply record still shows the stage as missing', async () => {
  const f = reviewedFixture()
  const gone = f.v2.peerReplies.find(r => r.reviewerMemberId != null).reviewerMemberId
  f.v2.peerReplies = f.v2.peerReplies.filter(r => String(r.reviewerMemberId) !== String(gone))
  const view = await overview(f)
  assert.equal(cell(member(view, gone), 'reply').summary, '未记录此阶段')
})

// User request 2026-12-07: one critique reads as numbered steps in time order, each saying who spoke.
const partialArrow = (view, f) => {
  const row = f.v2.critiqueLedger.find(r => r.response === '部分承认')
  return { row, arrow: view.arrows.find(a => a.targetId === row.targetId && a.label.includes('部分承认')) }
}

test('a critique reads as numbered steps in time order and the reply comes last with its timing', async () => {
  const f = reviewedFixture()
  for (const r of f.v2.peerResponses) r.replyStances = ['坚持', '部分承认']
  const row = f.v2.critiqueLedger.find(r => r.response === '部分承认')
  Object.assign(row, { reply: '仍坚持', replyReason: '保留部分仍缺少依据，F-2 只是历史参照。', disputeType: '推理' })
  const view = await overview(f)
  const { arrow } = partialArrow(view, f)
  const laneName = key => view.lanes.find(l => l.key === key).name
  assert.deepEqual(arrow.steps.map(s => s.title), ['① 质疑', '② 作者回应', '③ 作者重估', '④ 审查者答复'])
  assert.deepEqual(arrow.steps.map(s => s.speaker), [laneName(arrow.from), laneName(arrow.to), laneName(arrow.to), laneName(arrow.from)])
  assert.match(arrow.steps[0].text, new RegExp(row.explanation.slice(0, 10)))
  assert.match(arrow.steps[1].text, /部分承认/)
  assert.match(arrow.steps[1].text, /保留：/)
  assert.match(arrow.steps[3].note, /在作者重估之后，不改变本场概率/)
  assert.match(arrow.steps[3].text, /仍坚持/)
  assert.match(arrow.steps[3].text, /保留部分仍缺少依据/)
})

test('the probability change is shown once even when the author repeated it in the influence text', async () => {
  const f = reviewedFixture()
  const row = f.v2.critiqueLedger.find(r => r.changes && Object.values(r.changes).some(v => v !== 0))
  row.influenceText = '变化：跌幅超过31% 0　下跌10%–31% -3\n同事指出这一点，所以调整。'
  const view = await overview(f)
  const arrow = view.arrows.find(a => a.targetId === row.targetId && a.from === (row.reviewerMemberId != null ? `member:${row.reviewerMemberId}` : a.from))
  const reestimate = arrow.steps.find(s => s.title === '③ 作者重估')
  assert.equal((reestimate.text.match(/变化：/g) || []).length, 1, reestimate.text)
  assert.match(reestimate.text, /同事指出这一点，所以调整/)
})

test('an older meeting says its partial concession was not sent for reply; a full concession ends at the re-estimate', async () => {
  const f = reviewedFixture()
  const view = await overview(f)
  const { arrow } = partialArrow(view, f)
  assert.equal(arrow.steps.at(-1).title, '④ 审查者答复')
  assert.match(arrow.steps.at(-1).text, /未送审查者答复：这场会议只把坚持的意见送答复/)
  const accepted = f.v2.critiqueLedger.find(r => r.response === '承认' && r.reviewerMemberId != null)
  const full = view.arrows.find(a => a.targetId === accepted.targetId && a.from === `member:${accepted.reviewerMemberId}`)
  assert.ok(!full.steps.some(s => s.title === '④ 审查者答复'), 'nothing to answer after a full concession')
})

test('the author-response cell links each partial concession and insistence to its critiques', async () => {
  const f = reviewedFixture()
  const view = await overview(f)
  for (const lane of view.lanes.filter(l => l.kind === 'member')) {
    const response = f.v2.peerResponses.find(r => String(r.authorId) === String(lane.memberId))
    if (!response) continue
    const responseCell = cell(lane, 'response')
    for (const stance of ['部分承认', '坚持']) {
      const count = response.items.filter(i => i.response === stance).length
      const link = (responseCell.links || []).find(l => l.stance === stance)
      if (!count) { assert.equal(link, undefined); continue }
      assert.equal(link.label, `${stance} ${count}`)
      assert.equal(link.keys.length, count)
      for (const key of link.keys) assert.ok(view.arrows.some(a => a.key === key), key)
    }
  }
})
