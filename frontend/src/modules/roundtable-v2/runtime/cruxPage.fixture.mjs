import { readFileSync } from 'node:fs'

const resource = path => readFileSync(new URL(`../../../../../src/test/resources/${path}`, import.meta.url), 'utf8')
const replay = JSON.parse(resource('crux-slice2b/subtle-replay.json'))
const clone = value => structuredClone(value)
const ids = [41, 17, 93]
const names = ['宏观策略分析师', '黄金需求研究员', '贵金属交易员']
const bins = ['A', 'B', 'C', 'D', 'E']
const labels = ['跌超31%', '跌10–31%', '±10%以内', '涨10–31%', '涨超31%']
const factIds = text => [...new Set(text.match(/[FLG]-\d+/g) || [])]
const block = (raw, heading) => raw.split(`【${heading}】`)[1].split('\n【')[0].trim()
const field = (text, name) => text.split(`${name}：`)[1]?.split('\n')[0] || ''
const prediction = '未来130个交易日联邦基金目标区间上限下降至少100个基点。'
export const resolvingData = '联邦基金目标区间公告；发布方：美联储；可判定日期：2027-06-10'
export const observable = '未来130个交易日联邦基金目标区间上限的累计下降基点数'
export const partialKept = '保留美元区间预测；G-2仍是缺口，不能把它作为已观测的利率走势。'
export const modelNames = { 'fixture-astra': 'Astra', 'fixture-sonnet': 'Sonnet' }
const probs = points => Object.fromEntries(bins.map((key, i) => [key, points[i] / 100]))
const outcomeText = points => '【结果题】' + labels.map((label, i) => `${label}：${points[i]}%`).join('　')
const changesText = changes => '变化：' + labels.map((label, i) => `${label} ${changes[bins[i]] > 0 ? '+' : ''}${changes[bins[i]]}`).join('　')
const zero = () => ({ A: 0, B: 0, C: 0, D: 0, E: 0 })

// These are API-shaped records, not output from the future page adapter.
export function reviewedFixture() {
  const meeting = { meetingId: 503, title: '现货黄金未来半年走势', status: 2,
    workflow: { templateKey: 'roundtable-v2' }, members: ids.map((id, i) => ({
      id, memberName: names[i], modelType: 'fixture-astra', sortOrder: i + 1
    })) }
  const v2 = { issueCard: JSON.parse(resource('crux-slice1/issue-card.json')),
    outcomeQuestion: JSON.parse(resource('crux-slice1/outcome.json')),
    facts: [
      { id: 'F-1', tier: 'F', statement: '现货黄金收盘3606.57美元/盎司。' },
      { id: 'F-2', tier: 'F', statement: '滚动130日收益中位数12.08%，历史上涨占74.87%。' },
      { id: 'L-3', tier: 'L', statement: '黄金ETF十月持仓净增加19吨，尚未交叉核实。' },
      { id: 'G-2', tier: 'G', question: '实际利率路径能否核实？' }
    ], research: [], answers: [], peerReviews: [], peerResponses: [], peerReplies: [], peerReestimates: [],
    critiqueLedger: [], targetClasses: [], cruxes: [], sourceChecks: [] }
  v2.outcomeQuestion.historyBins = { E: .1, C: .4, A: .1, D: .2, B: .2 }
  v2.outcomeQuestion.historySampleCount = 1170
  v2.outcomeQuestion.historyStartDate = '2021-12-08'
  v2.outcomeQuestion.historyEndDate = '2026-12-01'
  for (const [i, source] of replay.blind.members.entries()) {
    const drivers = source.drivers.map((d, n) => ({ id: `${ids[i]}-D${n + 1}`, claim: d.claim, basis: d.evidence,
      prediction: d.prediction, falsifier: d.falsification, outcomeImpact: d.outcome_impact,
      importance: d.importance, factIds: factIds(d.evidence) }))
    const points = bins.map(key => source.outcome[key])
    const rawText = outcomeText(points) + `\n理由：${source.reason}\n\n` + drivers.map((d, n) =>
      `【驱动 ${n + 1}】${d.claim}\n依据：${d.basis}\n我的预测：${d.prediction}\n什么情况说明我错了：${d.falsifier}\n对结果题的影响：${d.outcomeImpact}\n重要性：${d.importance}`).join('\n\n')
    v2.answers.push({ memberId: ids[i], memberName: names[i], skipped: false, rawText, drivers,
      answers: [{ questionId: 'OUTCOME', probabilities: probs(points), reasons: [{ text: source.reason, factIds: factIds(source.reason) }] }] })
    v2.research.push({ memberId: ids[i], memberName: names[i], rounds: [{ round: 1, questions: [
      { question: '起点价格是什么？', reused: ['F-1'] },
      { question: 'ETF流量如何？', leads: ['L-3'] },
      { question: '实际利率路径如何？', searched: ['G-2'] }
    ] }], facts: [] })
  }
  // Keep the actual experiment's fact base as well as the three compact display examples above.
  const originalFacts = JSON.parse(resource('crux-slice1/visible-facts.json'))
  for (const fact of originalFacts) if (!v2.facts.some(item => item.id === fact.id)) v2.facts.push(fact)

  const issues = [
    { authorId: 41, reviewerMemberId: 17, targetId: 'M41-D1', problemType: '跳步或跨期限',
      explanation: 'F-1只定义起点，不能排除同一窗口更快的降息路径。', response: '坚持',
      responseReason: 'F-2不能决定未来政策；我仍预测净降息不超过50个基点。',
      reply: '仍坚持', replyReason: 'F-1不是政策路径证据，双方预测仍不同。', disputeType: '预测',
      observable, reviewerPrediction: prediction, resolvingData },
    { authorId: 41, reviewerMemberId: 93, targetId: 'M41-D2', problemType: '有别的解释',
      explanation: 'L-3只提示一月流量，G-2没有给出利率路径。', response: '部分承认',
      responseReason: '接受L-3不能推出美元趋势，但保留独立区间预测。', kept: partialKept },
    { authorId: 41, reviewerMemberId: 17, targetId: 'M41-D3', problemType: '事实撑不住结论',
      explanation: 'F-2的历史分布不足以支持未来买盘强度。', response: '承认', responseReason: 'F-2只是参照，不保证未来需求。' },
    { authorId: 17, reviewerMemberId: 41, targetId: 'M17-D3', problemType: '事实读错',
      explanation: field(block(replay.calls[0].raw_reply_text, '审查 M2-D3'), '说明'),
      response: '坚持', responseReason: 'L-3是单月持仓，季度吨数需要核对同版报告。',
      reply: '仍坚持', replyReason: 'L-3不能裁决季度数据的统计口径，应核对原始报告。', disputeType: '事实口径' },
    { authorId: 93, reviewerMemberId: null, reviewerModel: 'fixture-sonnet', targetId: 'M93-D3',
      problemType: '有别的解释', explanation: 'F-1不能证明净多变化就是多头离场。', response: '坚持',
      responseReason: field(block(replay.calls[8].raw_reply_text, '回应 7'), '理由'),
      reply: '撤回', replyReason: '原文已区分净额与分项，接受作者对F-1的解释。' }
  ].map(item => ({ reviewerModel: 'fixture-astra', ...item }))
  for (const authorId of ids) {
    for (const reviewerMemberId of ids.filter(id => id !== authorId)) {
      v2.peerReviews.push(review(authorId, reviewerMemberId, 'fixture-astra', issues))
    }
  }
  v2.peerReviews.push(review(93, null, 'fixture-sonnet', issues))
  v2.redTeam = { model: 'fixture-sonnet', failed: false,
    rawText: resource('crux-slice2d/red-team.txt').replace('${FIRST_DRIVER}', 'M17-D1').replace('${THIRD_DRIVER}', 'M93-D1'),
    blocks: [
      { name: '结果题-偏离', conclusion: '有问题', problemType: '事实撑不住结论',
        explanation: '偏离质疑：F-2提供历史参照，合并分布为什么偏离基准？', targetIds: ids.map(id => `M${id}-O`) },
      { name: '结果题-居中', conclusion: '有问题', problemType: '有别的解释',
        explanation: '居中质疑：F-2并不保证未来居中，是否受共同保守假设挤压？', targetIds: ids.map(id => `M${id}-O`) },
      { name: '共同判断 1', problemType: '跳步或跨期限', explanation: '共同质疑：F-1不能推出未来降息幅度。', targetIds: ['M17-D1', 'M93-D1'] }
    ] }
  // Shorten the red-team source consistently in the raw and parsed records.
  for (const b of v2.redTeam.blocks) b.explanation = field(block(v2.redTeam.rawText, `红队 ${b.name}`), '说明')
  for (const b of v2.redTeam.blocks) for (const targetId of b.targetIds) issues.push({
    authorId: Number(targetId.match(/^M(\d+)/)[1]), reviewerMemberId: null, reviewerModel: 'fixture-sonnet',
    targetId, problemType: b.problemType, explanation: b.explanation, source: '红队', blockName: b.name,
    response: '承认', responseReason: 'F-2只是历史参照，接受对共同假设的审查。'
  })
  for (const [index, authorId] of ids.entries()) {
    const received = issues.filter(item => item.authorId === authorId)
    const opinions = received.map((item, i) => ({ ...Object.fromEntries(Object.entries(item).filter(([k]) =>
      ['authorId', 'reviewerMemberId', 'reviewerModel', 'targetId', 'problemType', 'explanation', 'source', 'blockName'].includes(k))),
      conclusion: '有问题', number: i + 1 }))
    const items = received.map((item, i) => ({ number: i + 1, response: item.response, reason: item.responseReason, kept: item.kept ?? null }))
    const response = { authorId, failed: false, opinions, items, rawText: items.map(item =>
      `【回应 ${item.number}】${item.response}\n理由：${item.reason}` + (item.kept ? `\n保留：${item.kept}` : '')).join('\n\n') }
    v2.peerResponses.push(response)
    const points = [[4, 20, 34, 28, 14], [4, 20, 38, 27, 11], [4, 24, 39, 28, 5]][index]
    const influences = items.filter(item => item.response !== '坚持').map((item, i) => ({ number: item.number,
      changes: i === 0 ? (index === 0 ? { A: 0, B: -3, C: -6, D: 0, E: 9 } : { A: 0, B: -3, C: -2, D: 0, E: 5 }) : zero(),
      text: i === 0 ? 'F-2只作参照，按接受的意见调整。' : `与意见 ${items.find(item => item.response !== '坚持').number} 重合，不重复调整。` }))
    const estimate = { authorId, failed: index === 2, fallback: index === 2,
      answers: [{ questionId: 'OUTCOME', probabilities: probs(points), reasons: [{ text: 'F-2为参照，按意见重新权衡。', factIds: ['F-2'] }] }],
      influences: index === 2 ? [] : influences,
      rawText: index === 2 ? '【结果题】\n理由：F-2为参照，但仍未给出概率。' : outcomeText(points) + '\n理由：F-2为参照，按意见重新权衡。\n\n' + influences.map(item =>
        `【影响 ${item.number}】\n${changesText(item.changes)}\n${item.text}`).join('\n\n') }
    if (index === 2) Object.assign(estimate, { reason: '重写后仍不合格：结果题缺少概率',
      firstRawReply: '【结果题】\n理由：F-2为参照，但未给出概率。' })
    v2.peerReestimates.push(estimate)
    for (const [i, item] of received.entries()) {
      const row = { ...item, kept: item.kept ?? null, changes: estimate.influences.find(n => n.number === i + 1)?.changes ?? null,
        influenceText: estimate.influences.find(n => n.number === i + 1)?.text ?? null }
      v2.critiqueLedger.push(row)
      if (!item.reply) continue
      const replyItem = { number: 1, opinionNumber: i + 1, targetId: item.targetId }
      for (const key of ['reply', 'replyReason', 'disputeType', 'observable', 'reviewerPrediction', 'resolvingData'])
        if (item[key]) replyItem[key] = item[key]
      const reply = { authorId, reviewerMemberId: item.reviewerMemberId, reviewerModel: item.reviewerModel, failed: false,
        opinions: [{ ...opinions[i], opinionNumber: i + 1, number: 1, response: '坚持', responseReason: item.responseReason }], items: [replyItem],
        rawText: `【答复 1】${item.reply}\n理由：${item.replyReason}` + (item.disputeType ? `\n分歧类型：${item.disputeType}` : '')
          + (item.observable ? `\n可观察量：${item.observable}\n我的预测：${item.reviewerPrediction}\n判定数据：${item.resolvingData}` : ''),
        cruxes: [], sourceChecks: [] }
      if (item.disputeType === '预测') {
        const crux = { ...item, authorPrediction: v2.answers[index].drivers[0].prediction }
        reply.cruxes.push(crux); v2.cruxes.push(crux)
      }
      if (item.disputeType === '事实口径') { reply.sourceChecks.push(clone(item)); v2.sourceChecks.push(clone(item)) }
      v2.peerReplies.push(reply)
    }
  }
  for (const id of ids) for (const suffix of ['O', 'D1', 'D2', 'D3', 'D4']) {
    const targetId = `M${id}-${suffix}`
    const rows = v2.critiqueLedger.filter(row => row.targetId === targetId)
    const classification = rows.some(row => row.reply === '仍坚持') ? '最终分歧'
      : rows.some(row => ['承认', '部分承认'].includes(row.response)) ? '经审查修正' : '经审查成立'
    v2.targetClasses.push({ targetId, classification })
  }
  const pool = values => ({ questionId: 'OUTCOME', title: v2.outcomeQuestion.title, kind: 'PROBABILITY', memberCount: 3,
    aggregateMode: 'C', options: bins.map((id, i) => ({ id, label: labels[i], mean: values[i] })), members: [] })
  const finalOutcome = pool([.04, .2133, .37, .2767, .1])
  v2.result = { outcome: finalOutcome, finalOutcome: clone(finalOutcome),
    blindOutcome: pool([.04, .2333, .3967, .2767, .0533]), blindMaxCumulativeGapPp: 1, finalMaxCumulativeGapPp: 9,
    answeredCount: 3, skippedCount: 0, loops: 0, conclusions: [], disputes: [], changes: [], openQuestions: ['实际利率路径能否核实？'],
    drivers: v2.answers.flatMap(a => a.drivers.map(d => ({ ...d, memberId: a.memberId, memberName: a.memberName }))),
    shadowVotes: ids.map((id, i) => ({ memberId: id, memberName: names[i], answers: [{ questionId: 'Q1', optionId: 'A',
      reasons: [{ text: '影子票私有理由，不作为结论依据。', factIds: ['F-1'] }] }] })) }
  v2.outcomeJudgement = { status: 'JUDGED', returnPct: 50, observedOptionId: 'E', observedLabel: '涨超31%',
    baseDate: '2026-12-01', baseClose: 3606.57, endDate: '2027-06-10', endClose: 5409.855, horizonTradingDays: 130,
    source: '本地价格夹具', priceCaliber: '现货黄金美元/盎司', pooled: { rps: .3161, brier: 1.0706 },
    blindPooled: { rps: .3554, brier: 1.1862 }, deliberationEffect: -.0393,
    history: { rps: .35, brier: 1.06 }, uniform: { rps: .3, brier: .8 }, randomWalk: { rps: .3611, brier: 1.1357 },
    members: ids.map((memberId, i) => ({ memberId, memberName: names[i], finalSource: i === 2 ? '盲答' : '再估',
      rps: [.2838, .3089, .3579][i], brier: [.9752, 1.051, 1.1922][i], blindRps: [.3565, .3518, .3579][i], blindBrier: [1.1954, 1.171, 1.1922][i] })) }
  const calls = []
  function call(stage, memberId, model, promptText, rawReply, extra = {}) {
    const n = calls.length + 1
    calls.push({ id: 5000 + n, meetingId: 503, runEpoch: 2, sequenceNumber: n, stage, memberId, model,
      systemText: memberId == null ? '你是独立审查员，不是议员。' : '按自己的专业视角独立判断。', promptText,
      rawReply, status: 'ok', errorMessage: null, durationMs: 500, attempt: 1, parentCallId: null,
      gmtCreate: `2026-12-03T10:${String(n).padStart(2, '0')}:00+08:00`, ...extra })
    return 5000 + n
  }
  for (const a of v2.answers) call('crux-blind-answer', a.memberId, 'fixture-astra', `请独立作答。\nF-1为起点；L-3为线索；G-2仍缺失。`, a.rawText)
  for (const r of v2.peerReviews) call('crux-peer-review', r.reviewerMemberId, r.reviewerModel,
    `请审查 M${r.authorId}-O 及所有驱动。\n作者完整答案：\n${v2.answers.find(a => a.memberId === r.authorId).rawText}`, r.rawText)
  call('crux-peer-red-team', null, 'fixture-sonnet', '请对称审查偏离和居中，共同判断至少涉及两位议员。\nF-1、F-2、L-3、G-2。', v2.redTeam.rawText,
    { systemText: '你是红队审查员，不是议员。' })
  for (const r of v2.peerResponses) call('crux-peer-response', r.authorId, 'fixture-astra', r.opinions.map(o =>
    `同事意见 ${o.number}（${o.targetId}）\n${o.explanation}\n问题类型：${o.problemType}`).join('\n\n'), r.rawText)
  for (const e of v2.peerReestimates) {
    const first = call('crux-peer-reestimate', e.authorId, 'fixture-astra', '请按同事意见和自己的回应重新估计；依据F-2。', e.firstRawReply || e.rawText)
    if (e.failed) call('crux-peer-reestimate-rewrite', e.authorId, 'fixture-astra', '请补齐五档概率，理由引用F-2。', e.rawText,
      { parentCallId: first, attempt: 2 })
  }
  for (const r of v2.peerReplies) call('crux-peer-reply', r.reviewerMemberId, r.reviewerModel,
    r.opinions.map(o => `答复 ${o.number}（${o.targetId}）\n你的原质疑：${o.explanation}\n作者回应：坚持\n作者理由：${o.responseReason}`).join('\n\n'), r.rawText)
  // The API returns calls, not provider invocation order inferred from member/model names.
  calls.reverse()
  v2.answers.reverse()
  v2.research.reverse()
  return { meeting, v2, calls }
}

function review(authorId, reviewerMemberId, reviewerModel, issues) {
  const items = ['O', 'D1', 'D2', 'D3', 'D4'].map(suffix => {
    const targetId = `M${authorId}-${suffix}`
    const item = issues.find(i => i.authorId === authorId && i.reviewerMemberId === reviewerMemberId && i.targetId === targetId)
    return { targetId, conclusion: item ? '有问题' : '没问题', problemType: item?.problemType ?? null,
      explanation: item?.explanation || 'F-1只确定起点，没有冒充未来观测。' }
  })
  return { authorId, reviewerMemberId, reviewerModel, failed: false, items, rawText: items.map(item =>
    `【审查 ${item.targetId}】结论：${item.conclusion}\n` + (item.problemType ? `问题类型：${item.problemType}\n` : '') + `说明：${item.explanation}`).join('\n\n') }
}

export function legacyFixture() {
  const v2 = JSON.parse(resource('crux-slice1/completed-view.json'))
  delete v2.discussionMode // The current API VO does not expose the stored mode.
  const meeting = { meetingId: 499, status: 2, workflow: { templateKey: 'roundtable-v2' },
    members: v2.answers.map(a => ({ id: a.memberId, memberName: a.memberName, modelType: 'fixture-astra' })) }
  return { meeting, v2, calls: [] }
}

export function cardFixture() {
  return JSON.parse(readFileSync(new URL('../../../../scripts/fixtures/roundtable-v2-meeting-99.json', import.meta.url), 'utf8'))
}

export function failureFixture() {
  const f = reviewedFixture(), { v2 } = f
  v2.peerReviews.push({ authorId: 17, reviewerMemberId: null, reviewerModel: 'fixture-external-401', failed: true,
    stage: 'crux-peer-review', reason: 'Claude CLI 401 Unauthorized', items: [] })
  const response = v2.peerResponses.find(r => r.authorId === 17)
  Object.assign(response, { failed: true, stage: 'crux-peer-response', reason: '超出调用上限', items: [], rawText: null })
  v2.peerReplies = v2.peerReplies.filter(r => r.authorId !== 17)
  v2.sourceChecks = []
  for (const row of v2.critiqueLedger.filter(r => r.authorId === 17)) {
    Object.assign(row, { response: '未回应', responseReason: null, kept: null, changes: null, influenceText: null })
    for (const key of ['reply', 'replyReason', 'disputeType']) delete row[key]
  }
  for (const row of v2.targetClasses.filter(r => ['M17-O', 'M17-D1', 'M17-D3'].includes(r.targetId))) row.classification = '未回应'
  const estimate = v2.peerReestimates.find(e => e.authorId === 17)
  Object.assign(estimate, { failed: true, fallback: true, reason: '超出调用上限', influences: [], rawText: null,
    answers: clone(v2.answers.find(a => a.memberId === 17).answers) })
  const valid = v2.peerReestimates.find(e => e.authorId === 41)
  valid.answers[0].probabilities = probs([10, 20, 28, 28, 14])
  valid.rawText = valid.rawText.replace(outcomeText([4, 20, 34, 28, 14]), outcomeText([10, 20, 28, 28, 14]))
  Object.assign(valid, { unexplainedOutcome: ['OUTCOME'], reason: '未说明理由：跌超31%还差6点，±10%以内还差-6点' })
  const reply = v2.peerReplies.find(r => r.authorId === 93)
  Object.assign(reply, { failed: true, stage: 'crux-peer-reply', reason: '超出调用上限', rawText: null,
    items: [{ number: 1, opinionNumber: 1, targetId: 'M93-D3', reply: '未答复' }] })
  const row = v2.critiqueLedger.find(r => r.targetId === 'M93-D3')
  Object.assign(row, { reply: '未答复', replyReason: null })
  v2.targetClasses.find(r => r.targetId === 'M93-D3').classification = '最终分歧'
  f.calls = f.calls.filter(c => !(c.memberId === 17 && ['crux-peer-response', 'crux-peer-reestimate'].includes(c.stage))
    && !(c.stage === 'crux-peer-reply' && (c.memberId === 41 || c.memberId === null)))
  f.calls.find(c => c.stage === 'crux-peer-reestimate' && c.memberId === 41).rawReply = valid.rawText
  f.calls.forEach(c => { if (c.sequenceNumber >= 11) c.sequenceNumber++ })
  f.calls.push({ id: 5999, meetingId: 503, runEpoch: 2, sequenceNumber: 11, stage: 'crux-peer-review', memberId: null,
    model: 'fixture-external-401', systemText: '独立审查员，不是议员。', promptText: '请审查 M17-O。', rawReply: null,
    status: 'failed', errorMessage: 'Claude CLI 401 Unauthorized', attempt: 1, parentCallId: null, gmtCreate: null })
  delete v2.outcomeJudgement
  const finalMeans = [.06, .2233, .3567, .2767, .0833]
  for (const pool of [v2.result.outcome, v2.result.finalOutcome]) pool.options.forEach((o, i) => { o.mean = finalMeans[i] })
  v2.result.finalMaxCumulativeGapPp = 9
  return f
}

export function redReplyFixture() {
  const f = reviewedFixture(), { v2 } = f
  const row = v2.critiqueLedger.find(r => r.targetId === 'M93-D1' && r.source === '红队')
  Object.assign(row, { response: '坚持', responseReason: 'F-1只给起点，我保留净降息不超过50个基点的预测。',
    reply: '仍坚持', replyReason: 'F-2不能确定未来政策，我仍预测更快降息。', disputeType: '预测',
    observable, reviewerPrediction: prediction, resolvingData })
  v2.targetClasses.find(r => r.targetId === 'M93-D1').classification = '最终分歧'
  const response = v2.peerResponses.find(r => r.authorId === 93)
  Object.assign(response.items.find(i => i.number === 4), { response: '坚持', reason: row.responseReason })
  response.rawText = response.items.map(i => `【回应 ${i.number}】${i.response}\n理由：${i.reason}`).join('\n\n')
  const responseCall = f.calls.find(c => c.memberId === 93 && c.stage === 'crux-peer-response')
  responseCall.rawReply = response.rawText
  const crux = { ...row, authorPrediction: v2.answers.find(a => a.memberId === 93).drivers[0].prediction }
  v2.cruxes.push(crux)
  const reply = { authorId: 93, reviewerMemberId: null, reviewerModel: 'fixture-sonnet', source: '红队', failed: false,
    opinions: [{ ...response.opinions[3], number: 1, opinionNumber: 4, response: '坚持', responseReason: row.responseReason }],
    items: [{ number: 1, opinionNumber: 4, targetId: 'M93-D1', reply: row.reply, replyReason: row.replyReason,
      disputeType: '预测', observable, reviewerPrediction: prediction, resolvingData }], cruxes: [crux], sourceChecks: [],
    rawText: `【答复 1】仍坚持\n理由：${row.replyReason}\n分歧类型：预测\n可观察量：${observable}\n我的预测：${prediction}\n判定数据：${resolvingData}` }
  v2.peerReplies.push(reply)
  f.calls.push({ id: 5030, meetingId: 503, runEpoch: 2, sequenceNumber: 30, memberId: null, model: 'fixture-sonnet',
    stage: 'crux-peer-reply', status: 'ok', attempt: 1, parentCallId: null, gmtCreate: '2026-12-03T10:30:00+08:00',
    systemText: '你是红队审查员，不是议员。', promptText: `答复 1（M93-D1）\n你的原质疑：${row.explanation}\n作者理由：${row.responseReason}`,
    rawReply: reply.rawText })
  return f
}

export function deepFreeze(value) {
  if (value && typeof value === 'object') { Object.freeze(value); Object.values(value).forEach(deepFreeze) }
  return value
}
