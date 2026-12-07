// Pure display adapters for the stored crux records and call archive.
const STAGES = [
  ['research', '研究'], ['blind', '盲答'], ['review', '同伴审查'], ['response', '作者回应'],
  ['reply', '审查者答复'], ['reestimate', '再估'], ['result', '结果']
]
const CALL_STAGES = {
  'crux-blind-answer': ['blind', '盲答'], 'shadow-card-vote': ['shadow', '影子投票'],
  'crux-peer-review': ['review', '同伴审查'], 'crux-peer-red-team': ['review', '红队审查'],
  'crux-peer-response': ['response', '作者回应'], 'crux-peer-reply': ['reply', '审查者答复'],
  'crux-peer-reestimate': ['reestimate', '再估'], research_plan: ['research', '研究计划'],
  research_match: ['research', '资料比对'], issue_card: ['card', '问题卡'],
  source_check: ['facts', '来源核对'], source_appeal: ['facts', '核对异议'],
  evidence_plan: ['research', '取证计划'], evidence_search: ['research', '取证搜索'], summary: ['result', '会议总结']
}
const FIELD_LABELS = {
  targetId: '目标', targetIds: '涉及目标', factIds: '事实编号', questions: '问题', question: '问题',
  questionId: '题目', memberId: '议员', memberName: '议员', authorId: '作者', reviewerMemberId: '审查者',
  reviewerModel: '审查模型', model: '模型', modelType: '模型', problemType: '问题类型', explanation: '说明',
  response: '回应', responseReason: '回应理由', reason: '理由', reasons: '理由', kept: '保留',
  reply: '答复', replyReason: '答复理由', rawText: '原文', rawReply: '回复', text: '内容',
  claim: '判断', basis: '依据', prediction: '我的预测', falsifier: '什么情况说明我错了',
  outcomeImpact: '对结果题的影响', importance: '重要性', probabilities: '概率', options: '选项',
  id: '编号', label: '选项', mean: '平均概率', title: '题目', answers: '答案', drivers: '驱动',
  conclusion: '结论', observable: '可观察量', authorPrediction: '作者预测', reviewerPrediction: '审查者预测',
  resolvingData: '判定数据', disputeType: '分歧类型', source: '来源', statement: '事实', tier: '资料层级',
  failed: '失败', errorMessage: '失败原因', number: '编号', opinionNumber: '意见编号', changes: '变化',
  influences: '影响', items: '条目', opinions: '同事意见', blocks: '审查块', name: '名称', blockName: '审查块',
  sourceChecks: '来源核对', cruxes: '争议点', unexplainedOutcome: '未说明理由',
  blindMaxCumulativeGapPp: '盲答最大累计分歧', finalMaxCumulativeGapPp: '最终最大累计分歧',
  historyBins: '历史分布', historySampleCount: '历史样本数', historyStartDate: '样本开始', historyEndDate: '样本结束',
  topic: '主题', asOf: '资料截至日', horizon: '预测期限', horizonTradingDays: '交易日数',
  kind: '题型', unit: '单位', lower: '下界', upper: '上界', status: '状态', classification: '分类'
}
const list = value => Array.isArray(value) ? value : []
const same = (a, b) => a != null && b != null && String(a) === String(b)
const join = values => values.filter(Boolean).join('\n')
const signed = n => `${Number(n) > 0 ? '+' : ''}${n}`
const memberKey = id => `member:${id}`
const reviewerKey = row => row.reviewerMemberId != null ? memberKey(row.reviewerMemberId)
  : `${row.source === '红队' ? 'redTeam' : 'external'}:${row.reviewerModel || ''}`
const identity = row => [reviewerKey(row), row.authorId, row.targetId, row.blockName || ''].join('|')
const baseStage = stage => String(stage || '').replace(/[-_]rewrite$/, '')
const stageOf = call => CALL_STAGES[baseStage(call.stage)] || ['other', '其他记录']
const stageLabel = call => stageOf(call)[1] + (/[-_]rewrite$/.test(call.stage) ? '（重写）' : '')

export function isCruxView(v2) {
  if (v2 && Object.hasOwn(v2, 'discussionMode')) return v2.discussionMode === 'CRUX'
  return Boolean(v2 && (Array.isArray(v2.result?.shadowVotes) || Array.isArray(v2.result?.drivers)
    || list(v2.answers).some(answer => Array.isArray(answer.drivers))))
}

function jsonProse(value) {
  if (value == null) return '未记录'
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (Array.isArray(value)) return value.map(jsonProse).join('；')
  if (typeof value === 'string') return displayText(value)
  if (typeof value !== 'object') return String(value)
  return Object.entries(value).map(([key, item]) => `${FIELD_LABELS[key] || (/^[\u4e00-\u9fff]/u.test(key) ? key : '条目')}：${jsonProse(item)}`).join('\n')
}

// Read balanced JSON fragments without changing ordinary sectioned prose.
function displayText(input) {
  if (input == null) return ''
  if (typeof input !== 'string') return jsonProse(input)
  let result = '', cursor = 0
  while (cursor < input.length) {
    const start = input.slice(cursor).search(/[\[{]/)
    if (start < 0) { result += input.slice(cursor); break }
    const at = cursor + start
    result += input.slice(cursor, at)
    let depth = 0, quoted = false, escaped = false, end = at
    for (; end < input.length; end++) {
      const c = input[end]
      if (quoted) {
        if (escaped) escaped = false
        else if (c === '\\') escaped = true
        else if (c === '"') quoted = false
      } else if (c === '"') quoted = true
      else if (c === '{' || c === '[') depth++
      else if ((c === '}' || c === ']') && --depth === 0) { end++; break }
    }
    const fragment = input.slice(at, end)
    try { result += jsonProse(JSON.parse(fragment)) } catch {
      result += fragment.replace(/[{}]/g, '').replace(/"([a-zA-Z][\w]*)"\s*:/g,
        (_, key) => `${FIELD_LABELS[key] || '条目'}：`)
    }
    cursor = end
  }
  return result.replace(/[{}]/g, '').replace(/\b[a-z]+[A-Z][a-zA-Z]*\b/g, word => FIELD_LABELS[word] || word)
    .replace(/crux-(?:peer-[a-z-]+|blind-answer(?:-rewrite)?)/g,
      stage => CALL_STAGES[baseStage(stage)] ? stageLabel({ stage }) : '会议阶段')
}

function options(v2) {
  return list(v2.outcomeQuestion?.options).length ? v2.outcomeQuestion.options
    : list(v2.result?.outcome?.options)
}
function probabilityText(probabilities, v2, decimals = null) {
  return options(v2).map(o => {
    const value = probabilities?.[o.id]
    const percent = value == null ? '未记录' : `${decimals == null ? +(Number(value) * 100).toFixed(1) : (Number(value) * 100).toFixed(decimals)}%`
    return `${displayText(o.label)} ${percent}`
  }).join('　')
}
function answerText(answer, v2) {
  if (!answer) return ''
  const outcome = list(answer.answers).find(a => a.questionId === (v2.outcomeQuestion?.id || 'OUTCOME'))
  return join([
    outcome && `结果题：${probabilityText(outcome.probabilities, v2)}`,
    ...list(outcome?.reasons).map(r => `理由：${displayText(r.text)} ${list(r.factIds).join('、')}`),
    ...list(answer.drivers).map((d, i) => join([
      `驱动 ${i + 1}：${displayText(d.claim)}`, d.basis && `依据：${displayText(d.basis)}`,
      d.prediction && `我的预测：${displayText(d.prediction)}`, d.falsifier && `什么情况说明我错了：${displayText(d.falsifier)}`,
      d.outcomeImpact && `对结果题的影响：${displayText(d.outcomeImpact)}`, list(d.factIds).join('、')
    ]))
  ])
}
function changesText(changes, v2) {
  if (!changes) return ''
  return '变化：' + options(v2).map(o => `${displayText(o.label)} ${changes[o.id] == null ? '未记录' : signed(changes[o.id])}`).join('　') + '（百分点）'
}
function responseText(item, target = '') {
  return join([`意见 ${item.number}${target ? `（${target}）` : ''}：${item.response || '未回应'}`,
    item.reason && `理由：${displayText(item.reason)}`, item.kept && `保留：${displayText(item.kept)}`])
}
function replyText(item) {
  return join([`答复 ${item.number}${item.targetId ? `（${item.targetId}）` : ''}：${item.reply || '未答复'}`,
    item.replyReason && `理由：${displayText(item.replyReason)}`, item.disputeType && `分歧类型：${displayText(item.disputeType)}`,
    item.observable && `可观察量：${displayText(item.observable)}`, item.reviewerPrediction && `审查者预测：${displayText(item.reviewerPrediction)}`,
    item.resolvingData && `判定数据：${displayText(item.resolvingData)}`])
}
function reviewText(item) {
  return join([`${item.targetId || item.name}：${item.conclusion || '有问题'}`,
    list(item.targetIds).length && `涉及：${item.targetIds.join('、')}`,
    item.problemType && `问题类型：${displayText(item.problemType)}`, item.explanation && `说明：${displayText(item.explanation)}`])
}
function noticesFor(record, stage) {
  const notices = []
  if (record.skipped) notices.push(`未形成有效盲答：${displayText(record.reason || '作答不合格')}`)
  if (record.failed) notices.push(`${{ review: '审查失败，未审', response: '未回应', reply: '未答复', reestimate: '再估失败' }[stage] || '失败'}：${displayText(record.reason || '未记录原因')}`)
  if (record.fallback) notices.push('沿用盲答')
  if (list(record.unexplainedOutcome).length) notices.push(displayText(record.reason || '未说明理由'))
  if (!record.failed && !list(record.unexplainedOutcome).length && record.reason) notices.push(displayText(record.reason))
  return notices
}
function meetingNotices(v2, meeting) {
  const notices = []
  if (Number(meeting?.status) === 5) notices.push(`已暂停：${displayText(meeting?.workflow?.blockedReason || '手动暂停，没有记录原因')}`)
  if (v2.cardGate?.pending) notices.push('问题卡待确认，确认后开始取证')
  if (!v2.issueCard && !v2.result) notices.push(Number(meeting?.status) === 0 ? '会议未开始，等待生成问题卡。' : '问题卡尚未生成。')
  if (!list(v2.answers).length && !v2.result) {
    if (v2.issueCard) notices.push(join([`问题卡：${displayText(v2.issueCard.topic)}`,
      ...list(v2.issueCard.subQuestions).map(q => `${q.id}：${displayText(q.title)}`)]))
    for (const fact of list(v2.facts).filter(f => f.tier === 'G')) notices.push(`资料缺口 ${fact.id}：${displayText(fact.statement || fact.question)}`)
  }
  return notices
}
function researchView(research) {
  const questions = list(research?.rounds).flatMap(r => list(r.questions))
  const pending = list(research?.rounds).flatMap(r => list(r.pending))
  return {
    summary: `研究 ${questions.length} 题${research.inProgress ? '（进行中）' : ''}`,
    details: [...questions.map(q => join([displayText(q.question), list(q.reused).length && `复用资料：${q.reused.join('、')}`,
      list(q.leads).length && `低置信线索：${q.leads.join('、')}`, list(q.searched).length && `新查资料：${q.searched.join('、')}`])),
    ...pending.map(q => `待查问题：${displayText(q)}`)]
  }
}
function recordText(entry, v2) {
  const r = entry.record
  let body = ''
  if (entry.stage === 'research') {
    const research = researchView(r)
    body = join([research.summary, ...research.details])
  }
  if (entry.stage === 'blind') body = answerText(r, v2)
  if (entry.stage === 'review') body = (entry.kind === 'redTeam' ? list(r.blocks) : list(r.items)).map(reviewText).join('\n\n')
  if (entry.stage === 'response') body = list(r.items).map(i => responseText(i, list(r.opinions).find(o => same(o.number, i.number))?.targetId)).join('\n\n')
  if (entry.stage === 'reply') body = list(r.items).map(replyText).join('\n\n')
  if (entry.stage === 'reestimate') body = join([answerText(r, v2), ...list(r.influences).map(i =>
    join([`影响 ${i.number}`, changesText(i.changes, v2), displayText(i.text)]))])
  return join([body, ...noticesFor(r, entry.stage)])
}
function records(v2) {
  return [
    ...list(v2.research).map(record => ({ record, stage: 'research', owner: memberKey(record.memberId), kind: 'member' })),
    ...list(v2.answers).map(record => ({ record, stage: 'blind', owner: memberKey(record.memberId), kind: 'member' })),
    ...list(v2.peerReviews).map(record => ({ record, stage: 'review', owner: reviewerKey(record), kind: record.reviewerMemberId != null ? 'member' : 'external' })),
    ...(v2.redTeam?.model ? [{ record: v2.redTeam, stage: 'review', owner: `redTeam:${v2.redTeam.model}`, kind: 'redTeam' }] : []),
    ...list(v2.peerResponses).map(record => ({ record, stage: 'response', owner: memberKey(record.authorId), kind: 'member' })),
    ...list(v2.peerReplies).map(record => ({ record, stage: 'reply', owner: reviewerKey(record), kind: record.source === '红队' ? 'redTeam' : record.reviewerMemberId != null ? 'member' : 'external' })),
    ...list(v2.peerReestimates).map(record => ({ record, stage: 'reestimate', owner: memberKey(record.authorId), kind: 'member' }))
  ]
}
function participants(v2, meeting, modelNames, entries) {
  const members = list(meeting?.members).length ? meeting.members
    : list(v2.answers).map(a => ({ id: a.memberId, memberName: a.memberName }))
  const lanes = members.map(m => ({ key: memberKey(m.id), kind: 'member', memberId: m.id,
    model: m.modelType, name: displayText(m.memberName || `议员 ${m.id}`) }))
  const external = new Map()
  for (const e of entries) {
    if (e.kind === 'member') continue
    const model = e.record.reviewerModel || e.record.model || ''
    external.set(e.owner, { key: e.owner, kind: e.kind, model,
      name: `${displayText(modelNames[model] || model)} · ${e.kind === 'redTeam' ? '红队' : '外审'}` })
  }
  return [...lanes, ...[...external.values()].sort((a, b) => a.key.localeCompare(b.key))]
}
function connector(row, v2) {
  return { key: `crux:${identity(row)}`, from: reviewerKey(row), to: memberKey(row.authorId), stage: 'reply',
    targetId: row.targetId, observable: displayText(row.observable),
    authorPrediction: typeof row.authorPrediction === 'object' ? probabilityText(row.authorPrediction, v2, 1) : displayText(row.authorPrediction),
    reviewerPrediction: displayText(row.reviewerPrediction), resolvingData: displayText(row.resolvingData) }
}
function sourceChecks(v2) {
  return list(v2.sourceChecks).map(row => ({ key: `source:${identity(row)}`, text: join([
    `来源核对 · ${row.targetId} · 事实口径`, displayText(row.explanation), displayText(row.replyReason)
  ]) }))
}
function poolView(pool, gap, v2) {
  if (!pool) return null
  return { bars: options(v2).map(o => {
    const value = list(pool.options).find(p => p.id === o.id)?.mean
    return { id: o.id, label: displayText(o.label), text: value == null ? '未记录' : `${(Number(value) * 100).toFixed(1)}%`,
      percent: value == null ? 0 : Number(value) * 100 }
  }), gapText: gap == null ? '最大成员累计分歧未记录' : `最大成员累计分歧 ${Number(gap).toFixed(1)} 个百分点` }
}
const score = value => value == null ? '' : Number(value).toFixed(4)
function scoresView(j) {
  if (j?.status !== 'JUDGED') return null
  return {
    blindRpsText: score(j.blindPooled?.rps), finalRpsText: score(j.pooled?.rps),
    blindBrierText: score(j.blindPooled?.brier), finalBrierText: score(j.pooled?.brier),
    effectText: j.deliberationEffect == null ? '' : (j.deliberationEffect > 0 ? '+' : '') + score(j.deliberationEffect),
    effectLabel: j.deliberationEffect == null ? '' : j.deliberationEffect < 0 ? '讨论后改善' : j.deliberationEffect > 0 ? '讨论后变差' : '讨论前后持平',
    historyRpsText: score(j.history?.rps), randomWalkRpsText: score(j.randomWalk?.rps), uniformRpsText: score(j.uniform?.rps),
    historyBrierText: score(j.history?.brier), randomWalkBrierText: score(j.randomWalk?.brier), uniformBrierText: score(j.uniform?.brier),
    members: list(j.members).map(m => ({ memberId: m.memberId, name: displayText(m.memberName), finalSource: m.finalSource || '',
      rpsText: score(m.rps), brierText: score(m.brier), blindRpsText: score(m.blindRps), blindBrierText: score(m.blindBrier) })),
    notices: j.historyUnavailable ? [displayText(j.historyUnavailable)] : [],
    observedText: join([j.observedLabel, j.endDate && `判定日期：${j.endDate}`])
  }
}

// Each response record names the stances sent back to the reviewer; one stored before 2026-12-07 has none and sent
// only 坚持. An empty reply row is then explained, unless a reply was due, which shows the stage as missing.
const replyStances = response => list(response.replyStances).length ? list(response.replyStances) : ['坚持']

function noReplyLabel(v2, laneKey) {
  const answered = list(v2.peerResponses).filter(r => !r.failed)
  const mine = answered.flatMap(r => list(r.opinions).filter(o => reviewerKey(o) === laneKey)
    .map(o => ({ stance: list(r.items).find(item => same(item.number, o.number))?.response, sent: replyStances(r) })))
  if (!mine.length || mine.some(m => m.sent.includes(m.stance))) return null
  return mine.some(m => m.stance === '部分承认')
    ? '未送答复：这场会议只把坚持的意见送审查者答复，部分承认的没有送'
    : '无需答复：作者全部承认了意见'
}

// A withdrawn reply to a partial concession means the part the author kept stands.
const replyLabel = row => row.response === '部分承认' && row.reply === '撤回' ? '保留部分成立' : row.reply

// Authors often repeat the change line inside their influence text; the step shows it once.
const withoutChangeLine = text => displayText(text || '').replace(/^\s*变化：[^\n]*\n?/u, '').trim()

/**
 * One critique as numbered steps in the order they happened, each naming who spoke (user request 2026-12-07).
 * The reviewer's reply comes after the author's re-estimate, so it is last and says it did not move this meeting.
 */
function critiqueSteps(row, v2, nameOf) {
  const reviewer = nameOf(reviewerKey(row)), author = nameOf(memberKey(row.authorId))
  const steps = [{ title: '① 质疑', speaker: reviewer, text: join([row.problemType && `问题类型：${displayText(row.problemType)}`,
    displayText(row.explanation)]) }]
  steps.push({ title: '② 作者回应', speaker: author, text: join([row.response || '未回应',
    row.responseReason && `理由：${displayText(row.responseReason)}`, row.kept && `保留：${displayText(row.kept)}`]) })
  const influence = withoutChangeLine(row.influenceText)
  if (row.changes || influence) steps.push({ title: '③ 作者重估', speaker: author, text: join([changesText(row.changes, v2), influence]) })
  if (!['坚持', '部分承认'].includes(row.response)) return steps
  const response = list(v2.peerResponses).find(r => same(r.authorId, row.authorId))
  const sent = response ? replyStances(response) : ['坚持']
  const text = !sent.includes(row.response) ? '未送审查者答复：这场会议只把坚持的意见送答复'
    : !row.reply ? '还没有答复记录'
      : join([row.response === '部分承认' && row.reply === '撤回' ? '撤回：保留部分成立' : row.reply,
        row.replyReason && `理由：${displayText(row.replyReason)}`, row.disputeType && `分歧类型：${displayText(row.disputeType)}`,
        row.observable && `可观察量：${displayText(row.observable)}`, row.reviewerPrediction && `审查者预测：${displayText(row.reviewerPrediction)}`,
        row.resolvingData && `判定数据：${displayText(row.resolvingData)}`])
  steps.push({ title: '④ 审查者答复', speaker: reviewer, note: '在作者重估之后，不改变本场概率', text })
  return steps
}

// The critiques behind "部分承认 N" / "坚持 N" in an author's response cell, as keys of the critique list.
function responseLinks(records) {
  return ['部分承认', '坚持'].map(stance => {
    const keys = records.flatMap(r => list(r.opinions)
      .filter(o => list(r.items).find(item => same(item.number, o.number))?.response === stance)
      .map(o => `critique:${identity({ ...o, authorId: o.authorId ?? r.authorId })}`))
    return keys.length ? { stance, label: `${stance} ${keys.length}`, keys } : null
  }).filter(Boolean)
}

export function buildCruxOverview(v2, meeting, { modelNames = {} } = {}) {
  if (!isCruxView(v2)) return null
  const entries = records(v2)
  const lanes = participants(v2, meeting, modelNames, entries)
  const nameOf = key => lanes.find(l => l.key === key)?.name || '参与者未记录'
  for (const lane of lanes) lane.cells = STAGES.map(([stage]) => {
    const own = entries.filter(e => e.owner === lane.key && e.stage === stage)
    let links = []
    let summary = lane.kind === 'member' ? '未记录此阶段' : '不参与此阶段'
    let details = own.map(e => recordText(e, v2)).filter(Boolean)
    const notices = own.flatMap(e => noticesFor(e.record, stage))
    if (own.length) summary = `${{ blind: '已作答', review: '审查', response: '回应', reply: '答复', reestimate: '再估' }[stage]} ${own.length} 份记录`
    if (stage === 'blind' && own.length) summary = `独立盲答 · ${own.reduce((n, e) => n + list(e.record.drivers).length, 0)} 个驱动判断`
    if (stage === 'reply' && !own.length && noReplyLabel(v2, lane.key)) summary = noReplyLabel(v2, lane.key)
    if (stage === 'research' && lane.kind === 'member') {
      const research = list(v2.research).find(r => same(r.memberId, lane.memberId))
      const researchCell = research ? researchView(research) : { summary: '未记录研究过程', details: [] }
      summary = researchCell.summary
      details = researchCell.details
    }
    if (stage === 'response' && own.length) {
      const items = own.flatMap(e => list(e.record.items))
      const count = stance => items.filter(i => i.response === stance).length
      summary = `收到 ${own.reduce((n, e) => n + list(e.record.opinions).length, 0)} 条意见：承认 ${count('承认')}、部分承认 ${count('部分承认')}、坚持 ${count('坚持')}`
      links = responseLinks(own.map(e => e.record).filter(r => !r.failed))
    }
    if (stage === 'result' && lane.kind === 'member') {
      details = list(v2.targetClasses).filter(c => c.targetId.startsWith(`M${lane.memberId}-`)).map(c => `${c.targetId}：${c.classification}`)
      summary = details.length ? `${details.length} 项审查结果` : '未记录目标分类'
    }
    return { stage, summary, details, notices, links }
  })
  return {
    title: displayText(meeting?.title || v2.issueCard?.topic || '争议点会议'), stages: STAGES.map(([key, label]) => ({ key, label })), lanes,
    arrows: list(v2.critiqueLedger).map(row => {
      const steps = critiqueSteps(row, v2, nameOf)
      return { key: `critique:${identity(row)}`, from: reviewerKey(row), to: memberKey(row.authorId),
        targetId: row.targetId, label: join([row.problemType, row.response, replyLabel(row)]).replaceAll('\n', ' · '),
        sourceLabel: row.source === '红队' ? '红队' : row.reviewerMemberId != null ? '同伴审查' : '外审', blockName: row.blockName || '',
        steps, text: steps.map(s => `${s.title}（${s.speaker}）\n${s.text}`).join('\n') }
    }),
    cruxConnectors: list(v2.cruxes).map(c => connector(c, v2)).sort((a, b) => a.key.localeCompare(b.key)), sourceChecks: sourceChecks(v2),
    result: { blind: poolView(v2.result?.blindOutcome, v2.result?.blindMaxCumulativeGapPp, v2),
      final: poolView(v2.result?.finalOutcome || v2.result?.outcome, v2.result?.finalMaxCumulativeGapPp, v2),
      classes: list(v2.targetClasses).map(c => ({ targetId: c.targetId, label: c.classification })), scores: scoresView(v2.outcomeJudgement) },
    notices: [...meetingNotices(v2, meeting), ...(v2.redTeam?.reason === '未设红队' || !v2.redTeam?.model ? ['未设红队'] : [])]
  }
}

function callOwner(call, entries) {
  if (call.memberId != null) return memberKey(call.memberId)
  if (baseStage(call.stage) === 'crux-peer-red-team' || /红队审查员/.test(call.systemText || '')) return `redTeam:${call.model}`
  // A reply keeps its reviewer's role even when both roles use the same model.
  const matches = entries.filter(e => e.stage === stageOf(call)[0] && e.record.rawText && e.record.rawText === call.rawReply
    && (e.record.reviewerModel || e.record.model) === call.model)
  if (new Set(matches.map(e => e.owner)).size === 1) return matches[0].owner
  return /^crux-peer-(?:review|reply)/.test(call.stage) ? `external:${call.model}` : 'host'
}
function matchRecord(call, owner, entries) {
  const candidates = entries.filter(e => e.owner === owner && e.stage === stageOf(call)[0])
  const rawMatches = candidates.filter(e => call.rawReply != null && [e.record.rawText, e.record.firstRawReply, e.record.rewriteRawReply].includes(call.rawReply))
  if (rawMatches.length === 1) return rawMatches[0]
  const targets = new Set((call.promptText || '').match(/M\d+-(?:O|D\d+)/g) || [])
  const narrowed = (rawMatches.length ? rawMatches : candidates).filter(e => targets.size && e.record.authorId != null
    && [...targets].every(t => t.startsWith(`M${e.record.authorId}-`)))
  return narrowed.length === 1 ? narrowed[0] : null
}
function timeText(value) {
  if (!value) return '时间未记录'
  // The server's timezone-less timestamps describe local Shanghai time.
  const normalized = /(?:Z|[+-]\d{2}:?\d{2})$/.test(value) ? value : value.replace(' ', 'T') + '+08:00'
  const date = new Date(normalized)
  return Number.isNaN(date.getTime()) ? '时间未记录' : new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
  }).format(date)
}
function message(key, speaker, label, text, extras = {}) {
  return { key, speaker, stageLabel: label, timeText: '时间未记录', original: { system: '', prompt: '', reply: '' },
    raw: { system: '', prompt: '', reply: '', notice: '' }, structuredText: text, notices: [], promptOpen: false, ...extras }
}
function callMessage(call, channel, entry, v2) {
  const original = { system: call.systemText ?? '', prompt: call.promptText ?? '', reply: call.rawReply ?? '' }
  const raw = Object.fromEntries(Object.entries(original).map(([k, v]) => [k, displayText(v)]))
  raw.notice = Object.keys(original).some(k => original[k] !== raw[k]) ? '含结构化内容的片段已转为中文，存储原文完整保留。' : ''
  const notices = []
  let structured = '未定位对应结构化记录。'
  if (entry) {
    const r = entry.record
    if (r.rawText === call.rawReply && !r.failed && !r.skipped) structured = recordText(entry, v2)
    else structured = join(['本次回复未解析为合格记录。', ...noticesFor(r, entry.stage)])
  }
  if (stageOf(call)[0] === 'shadow') structured = '影子投票只存档，不参与讨论结论。'
  if (stageOf(call)[0] === 'research') structured = displayText(call.rawReply) || '未记录研究回复。'
  if (call.status === 'failed') {
    notices.push(`调用失败：${displayText(call.errorMessage || '未记录原因')}`)
    structured = notices.join('\n')
  } else if (call.status === 'running') notices.push('调用进行中，尚未记录完整回复。')
  return message(`call:${call.id}`, channel.title, stageLabel(call), structured, {
    callId: call.id, sequenceNumber: call.sequenceNumber, timeText: timeText(call.gmtCreate), original, raw, notices
  })
}
function cruxChannel(row, v2, channels, callMessages) {
  const c = connector(row, v2)
  const who = key => channels.find(ch => ch.key === key)?.title || '未记录姓名'
  const response = list(v2.peerResponses).find(r => same(r.authorId, row.authorId))
  const opinion = list(response?.opinions).find(o => identity(o) === identity(row))
  const reply = list(v2.peerReplies).find(r => same(r.authorId, row.authorId) && reviewerKey(r) === reviewerKey(row))
  const replyItem = list(reply?.items).find(i => same(i.opinionNumber, opinion?.number) && i.targetId === row.targetId)
  const review = row.source === '红队' ? v2.redTeam
    : list(v2.peerReviews).find(r => same(r.authorId, row.authorId) && reviewerKey(r) === reviewerKey(row))
  const reviewItem = row.source === '红队' ? list(review?.blocks).find(b => b.name === row.blockName)
    : list(review?.items).find(i => i.targetId === row.targetId)
  const responseItem = list(response?.items).find(i => same(i.number, opinion?.number))
  const segments = [
    { stage: 'review', label: '同伴审查', owner: c.from, record: review, text: reviewText(reviewItem || row),
      heading: row.source === '红队' ? `红队 ${row.blockName}` : `审查 ${row.targetId}` },
    { stage: 'response', label: '作者回应', owner: c.to, record: response,
      text: responseText(responseItem || { number: opinion?.number || '', response: row.response, reason: row.responseReason, kept: row.kept }, row.targetId), heading: `回应 ${opinion?.number}` },
    { stage: 'reply', label: '审查者答复', owner: c.from, record: reply,
      text: replyText(replyItem || { ...row, number: '' }), heading: `答复 ${replyItem?.number}` }
  ]
  return { ...c, kind: 'crux', title: `争议点 · ${c.observable}`, messages: segments.map(s => {
    const matched = callMessages.filter(m => m.entry?.record === s.record && m.call.rawReply === s.record?.rawText && m.call.status === 'ok')
    const stored = matched.length === 1 ? matched[0] : null
    const whole = s.record?.rawText || ''
    const marker = `【${s.heading}】`, start = whole.indexOf(marker)
    const end = start < 0 ? -1 : whole.indexOf('【', start + marker.length)
    const excerpt = start < 0 ? '' : whole.slice(start, end < 0 ? undefined : end).trim()
    return message(`${c.key}:${s.stage}`, who(s.owner), s.label, s.text, {
      timeText: stored ? timeText(stored.call.gmtCreate) : '时间未记录',
      original: { system: '', prompt: '', reply: excerpt }, raw: { system: '', prompt: '', reply: displayText(excerpt),
        notice: excerpt ? '原文节选；完整提示词与回复见对应参与者频道。' : '未记录此条意见的原文，显示已存结构化记录。' }
    })
  }) }
}

export function buildCruxDialogue(v2, meeting, modelCalls, { modelNames = {} } = {}) {
  if (!isCruxView(v2)) return null
  const entries = records(v2)
  const channels = participants(v2, meeting, modelNames, entries).map(l => ({ ...l, title: l.name, messages: [] }))
  const host = { key: 'host', kind: 'host', title: '主持／程序', messages: [] }
  const notices = meetingNotices(v2, meeting)
  if (notices.length) host.messages.push(message('host:status', host.title, '会议进度', notices.join('\n\n')))
  const card = v2.issueCard || {}
  host.messages.push(message('host:card', host.title, '问题卡', join([displayText(meeting?.title || card.topic),
    card.asOf && `资料截至：${card.asOf}`, card.horizon && `期限：${card.horizon}`,
    ...list(card.subQuestions).map(q => `${q.id}：${displayText(q.title)}；${list(q.options).map(o => `${o.id} ${displayText(o.label)}`).join('、')}`)])))
  host.messages.push(message('host:facts', host.title, '事实底稿', list(v2.facts).map(f =>
    `${f.id} · ${{ F: '已核实', L: '低置信线索', G: '缺口' }[f.tier] || '资料'}：${displayText(f.statement || f.question)}`).join('\n\n')))
  for (const check of sourceChecks(v2)) host.messages.push(message(check.key, host.title, '来源核对', check.text))
  const callMessages = []
  for (const call of [...list(modelCalls)].sort((a, b) => Number(a.sequenceNumber) - Number(b.sequenceNumber))) {
    const owner = callOwner(call, entries)
    let channel = owner === 'host' ? host : channels.find(c => c.key === owner)
    if (!channel) {
      const kind = owner.startsWith('redTeam:') ? 'redTeam' : owner.startsWith('member:') ? 'member' : 'external'
      channel = { key: owner, kind, model: call.model, memberId: call.memberId,
        title: kind === 'member' ? `议员 ${call.memberId}` : `${modelNames[call.model] || call.model} · ${kind === 'redTeam' ? '红队' : '外审'}`, messages: [] }
      channels.push(channel)
    }
    const entry = matchRecord(call, owner, entries)
    const m = callMessage(call, channel, entry, v2)
    channel.messages.push(m)
    callMessages.push({ call, entry, message: m })
    if (call.status === 'failed' && channel !== host) host.messages.push(message(`host:${m.key}`, host.title, m.stageLabel, `${channel.title}：${m.notices.join('\n')}`))
  }
  for (const entry of entries) {
    const notices = noticesFor(entry.record, entry.stage)
    const channel = channels.find(c => c.key === entry.owner)
    const matched = callMessages.some(m => m.entry === entry)
    if (channel && (!matched || notices.length)) {
      const key = `record:${entry.owner}:${entry.stage}:${entry.record.authorId ?? entry.record.memberId ?? ''}`
      const text = recordText(entry, v2)
      channel.messages.push(message(key, channel.title, STAGES.find(([k]) => k === entry.stage)?.[1] || '记录', text, {
        notices: !matched && !entry.record.failed ? ['未记录对应调用原文，以下为已存结构化记录。'] : notices
      }))
    }
    if (notices.length) host.messages.push(message(`notice:${entry.owner}:${entry.stage}:${entry.record.authorId || ''}`, host.title,
      STAGES.find(([k]) => k === entry.stage)?.[1] || '记录', `${channel?.title || '参与者'}：${notices.join('\n')}`))
  }
  if (!list(modelCalls).length) host.messages.push(message('host:no-calls', host.title, '历史记录', '没有调用记录；原文未记录，保留已有结构化答案。'))
  const cruxes = [...list(v2.cruxes)].sort((a, b) => identity(a).localeCompare(identity(b))).map(r => cruxChannel(r, v2, channels, callMessages))
  const members = channels.filter(c => c.kind === 'member')
  const others = channels.filter(c => c.kind !== 'member').sort((a, b) => a.key.localeCompare(b.key))
  return { channels: [...members, ...others, ...cruxes, host] }
}
