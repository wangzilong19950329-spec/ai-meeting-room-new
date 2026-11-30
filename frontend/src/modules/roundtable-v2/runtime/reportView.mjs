/**
 * The report of a finished roundtable v2 meeting, built from the /roundtable-v2 view and the meeting detail:
 * a one-screen summary, the conclusions and disputes, how each question evolved stage by stage, each member's
 * track from research to the final answer, the process, the evidence, and the places the program marks for a
 * human to check. Pure data in, plain objects out; the page only renders them.
 */

import { rawRepliesOf, reestimateMaterials } from './reestimateAudit.mjs'

export const TIER_NAMES = { F: '已核实', L: '低置信', G: '缺口' }
export const CHECK_LABELS = {
  VERIFIED: ['原文一致', 'ok'], PARTIAL: ['部分一致', 'warn'], NOT_FOUND: ['原文没找到', 'bad'],
  REJECTED: ['原文不符', 'bad'], CONTRADICTED: ['原文不符', 'bad'], EVENT_NOT_FOUND: ['原文未提及这件事', 'bad'], UNAVAILABLE: ['没能核验', 'plain']
}
const DISPUTE_TYPES = { FACT: '事实分歧', INTERPRETATION: '解读分歧', ASSUMPTION: '假设分歧', RISK_PREFERENCE: '风险偏好分歧', UNCLASSIFIED: '未分类' }
const DISPUTE_STATUS = { UNRESOLVED: '仍有分歧', UNDECIDED: '证据不足', UNCLASSIFIED: '未分类', RESOLVED: '已被证据裁决' }
const FAILURE_WORDS = { meeting_selected_model_unavailable: '模型调用失败' }
const BAD_CHECK = new Set(['NOT_FOUND', 'REJECTED', 'CONTRADICTED'])
const OUTCOME_SHIFT_RECORDED = 1
const OUTCOME_SHIFT_NEEDS_REASON = 5

export const shortName = name => String(name || '').replace(/^股票/, '').slice(0, 2)
const stripTags = text => String(text || '').replace(/^【.*?】【.*?】/, '')

/** A failure reason in plain words: 「X」的模型调用失败（meeting_selected_model_unavailable） → 模型调用失败. */
export function plainFailure(reason) {
  let text = String(reason || '').replace(/^「.*?」的/, '')
  for (const [code, words] of Object.entries(FAILURE_WORDS)) {
    text = text.replace(`（${code}）`, '').replace(code, words)
  }
  return text.trim()
}

/** The largest gap between two distributions' cumulative probabilities over the ordered options, in points. */
export function cumulativeShiftPp(options, before, after) {
  let b = 0
  let a = 0
  let largest = 0
  for (const option of options || []) {
    b += Number(before?.[option.id] || 0)
    a += Number(after?.[option.id] || 0)
    largest = Math.max(largest, Math.abs(a - b))
  }
  return Math.round(largest * 1000) / 10
}

export function buildRoundtableV2Report(v2, meeting, { modelNames = {}, loadReestimateInput } = {}) {
  const ctx = roundtableContext(v2 || {}, meeting || {})
  const flags = auditFlags(ctx)
  return {
    header: header(ctx, modelNames),
    outcome: outcome(ctx),
    counts: {
      conclusions: (ctx.result.conclusions || []).length,
      disputes: (ctx.result.disputes || []).length,
      changes: (ctx.result.changes || []).length,
      gaps: (v2.facts || []).filter(f => f.tier === 'G').length,
      flags: flags.length
    },
    verdicts: verdicts(ctx),
    conclusions: conclusions(ctx),
    disputes: disputes(ctx),
    changes: changes(ctx),
    evolution: evolution(ctx),
    flags,
    tracks: Object.fromEntries((v2.answers || []).map(a => [a.memberName, track(ctx, a.memberName, loadReestimateInput)])),
    process: processSteps(ctx),
    evidence: evidence(ctx),
    tierOf: ctx.tierOf,
    fact: id => factView(ctx, id)
  }
}

export function roundtableContext(v2, meeting) {
  const card = v2.issueCard || {}
  const outcomeQuestion = v2.outcomeQuestion || null
  const outcomeId = outcomeQuestion?.id || 'OUTCOME'
  const questions = new Map()
  for (const q of card.subQuestions || []) questions.set(q.id, { title: q.title, labels: new Map((q.options || []).map(o => [o.id, o.label])) })
  if (outcomeQuestion) questions.set(outcomeId, { title: '结果题', labels: new Map((outcomeQuestion.options || []).map(o => [o.id, o.label])) })
  const facts = new Map([...(v2.facts || []), ...(v2.topUp?.added || [])].map(f => [f.id, f]))
  const checkList = Array.isArray(v2.sourceCheck) ? v2.sourceCheck : v2.sourceCheck?.checks || []
  const checks = new Map(checkList.map(c => [c.factId, c]))
  const result = v2.result || {}
  const stages = [{ key: 'blind', label: '盲答', list: v2.answers || [] }]
  if ((v2.informedAnswers || []).length) stages.push({ key: 'informed', label: '对照上一版', list: v2.informedAnswers })
  if ((v2.finalAnswers || []).length) stages.push({ key: 'r1', label: '第 1 轮再估', list: v2.finalAnswers })
  if ((v2.secondFinalAnswers || []).length) stages.push({ key: 'r2', label: '第 2 轮再估', list: v2.secondFinalAnswers })
  const active = (v2.answers || []).filter(a => !a.skipped).map(a => a.memberName)
  const choiceOf = (stage, member, qid) => {
    const record = stage.list.find(x => x.memberName === member)
    if (!record || record.skipped) return null
    return (record.answers || []).find(x => x.questionId === qid) || null
  }
  const optionText = (qid, id) => questions.get(qid)?.labels.get(id) || id
  const title = qid => qid === outcomeId ? '结果题' : questions.get(qid)?.title || qid
  const tierOf = id => facts.get(id)?.tier || (String(id).match(/^[FLG]/) || ['F'])[0]
  return { v2, meeting, card, outcomeQuestion, outcomeId, questions, facts, checkList, checks, result, stages, active, choiceOf, optionText, title, tierOf }
}

function checkLabel(check) {
  const [label, tone] = CHECK_LABELS[check?.status] || [check?.status || '', 'plain']
  return { label, tone }
}

export function factView(ctx, id) {
  const f = ctx.facts.get(id)
  if (!f) return { id, missing: true }
  const check = f.challengeCheck || f.sourceCheck || ctx.checks.get(id)
  let host = ''
  try { host = f.source ? new URL(f.source).hostname.replace(/^www\./, '') : '' } catch { host = f.source || '' }
  return {
    id, tier: f.tier, tierName: TIER_NAMES[f.tier] || '', text: f.tier === 'G' ? `没能核实：${f.question || ''}` : f.statement || '',
    period: f.period || '', source: f.source || '', host, askedBy: f.askedBy || '', check: check ? checkLabel(check) : null,
    checkNote: check?.userChallenge ? `你质疑后原文复核：${check.status === 'UNAVAILABLE' ? '未能核对，保留原事实。' : ''}${check.explanation || ''}` : check?.explanation || '',
    challengeReason: check?.challengeReason || '', challenge: { type: 'CHALLENGE_FACT', factId: id }
  }
}

function header(ctx, modelNames) {
  const skipped = new Map((ctx.v2.answers || []).filter(a => a.skipped).map(a => [a.memberName, plainFailure(a.reason)]))
  return {
    title: ctx.meeting.title || ctx.card.topic || '',
    statusName: ctx.meeting.statusName || '',
    asOf: ctx.card.asOf || '',
    horizon: ctx.card.horizon || '',
    symbol: ctx.card.stock?.symbol || '',
    loops: ctx.result.loops || 0,
    skippedCount: skipped.size,
    review: ctx.v2.review ? { parentTitle: ctx.v2.review.parentTitle || '', parentAsOf: ctx.v2.review.parentAsOf || '' } : null,
    members: (ctx.meeting.members || []).map(m => ({
      name: m.memberName,
      model: modelNames[m.modelType] || m.modelType || '',
      down: skipped.has(m.memberName),
      downReason: skipped.get(m.memberName) || ''
    }))
  }
}

function lastStage(ctx) {
  return ctx.stages[ctx.stages.length - 1]
}

function outcome(ctx) {
  const pooled = ctx.result.outcome
  const q = ctx.outcomeQuestion
  if (!pooled || !q) return null
  const finals = lastStage(ctx).list.filter(a => !a.skipped)
  return {
    title: q.title || pooled.title || '',
    baseClose: q.baseClose ?? null,
    horizonTradingDays: q.horizonTradingDays ?? null,
    pooled: (pooled.options || []).map(o => ({ id: o.id, label: o.label, mean: o.mean, min: o.min, max: o.max })),
    members: finals.map(a => {
      const p = (a.answers || []).find(x => x.probabilities)?.probabilities
      return p ? { name: a.memberName, probabilities: q.options.map(o => Number(p[o.id] || 0)) } : null
    }).filter(Boolean)
  }
}

function verdicts(ctx) {
  return [
    ...(ctx.result.conclusions || []).map(c => ({ qid: c.questionId, title: c.title, answer: c.optionLabel,
      support: c.support, total: c.total, afterDispute: Boolean(c.resolvedAfterDispute), dispute: false })),
    ...(ctx.result.disputes || []).map(d => ({ qid: d.questionId, title: d.title, dispute: true,
      answer: `分歧：${(d.positions || []).map(p => `${p.optionLabel} ${(p.members || []).length} 人`).join(' / ')}` }))
  ]
}

const reasonsOf = reasons => (reasons || []).map(r => ({ text: r.text || '', factIds: r.factIds || [], rebut: r.use === '反驳' }))
const membersOf = members => (members || []).map(m => ({ name: m.memberName, reasons: reasonsOf(m.reasons), falsifier: m.falsifier || '' }))

function conclusions(ctx) {
  const changed = new Set((ctx.result.changes || []).map(c => c.questionId))
  return (ctx.result.conclusions || []).map(c => ({
    qid: c.questionId, title: c.title, answer: c.optionLabel, support: c.support, total: c.total,
    afterDispute: Boolean(c.resolvedAfterDispute), changed: changed.has(c.questionId), userInfluenced: Boolean(c.userInfluenced),
    members: membersOf(c.members)
  }))
}

function disputes(ctx) {
  return (ctx.result.disputes || []).map(d => ({
    qid: d.questionId, title: d.title,
    typeLabel: DISPUTE_TYPES[d.type] || d.type || '未分类', statusLabel: DISPUTE_STATUS[d.status] || d.status || '',
    crux: d.crux || '',
    positions: (d.positions || []).map(p => ({ label: p.optionLabel, members: membersOf(p.members) }))
  }))
}

function changes(ctx) {
  return (ctx.result.changes || []).map(c => ({
    memberName: c.memberName,
    what: c.shiftPp != null ? `结果题：最大变动 ${c.shiftPp} 个百分点`
      : `${ctx.title(c.questionId)}：${ctx.optionText(c.questionId, c.from)} → ${ctx.optionText(c.questionId, c.to)}`,
    reason: c.reason || '',
    unexplained: Boolean(c.unexplained)
  }))
}

/** What one stage's answer changed from the answer before it, one line per change. */
export function changeLines(ctx, final, first) {
  if (!final || final.skipped) return ['未参加']
  const before = new Map((first?.answers || []).map(a => [a.questionId, a]))
  const lines = []
  for (const a of final.answers || []) {
    const b = before.get(a.questionId)
    if (!b) continue
    if (a.probabilities && b.probabilities && ctx.outcomeQuestion) {
      const shift = cumulativeShiftPp(ctx.outcomeQuestion.options, b.probabilities, a.probabilities)
      if (shift >= OUTCOME_SHIFT_RECORDED) {
        lines.push(`结果题：最大变动 ${shift} 个百分点` + (a.changeReason ? `（${a.changeReason}）` : shift >= OUTCOME_SHIFT_NEEDS_REASON ? '（未说明理由）' : ''))
      }
    } else if (a.optionId && b.optionId && a.optionId !== b.optionId) {
      lines.push(`${ctx.title(a.questionId)}：${ctx.optionText(a.questionId, b.optionId)} → ${ctx.optionText(a.questionId, a.optionId)}`
        + (a.changeReason ? `（${a.changeReason}）` : ''))
    }
  }
  return lines.length ? lines : ['没有改变']
}

function citedUpTo(ctx, qid, stageIndex) {
  return new Set(ctx.stages.slice(0, stageIndex).flatMap(s => s.list.flatMap(a =>
    (a.answers || []).filter(x => x.questionId === qid).flatMap(x => (x.reasons || []).flatMap(r => r.factIds || [])))))
}

/** What happened before a stage, for one question: cross-examination, red team, source checks. */
function eventsBefore(ctx, stageIndex, qid) {
  const stage = ctx.stages[stageIndex]
  const events = []
  const exams = stage.key === 'r1' ? ctx.v2.crossExams || [] : stage.key === 'r2' ? ctx.v2.secondCrossExams || [] : []
  for (const e of exams) {
    if (e.questionId !== qid) continue
    events.push(e.failed ? '交锋没能完成'
      : `交锋：${shortName(e.a?.memberName)}质询${shortName(e.b?.memberName)}，${shortName(e.b?.memberName)}${e.stance || '回应'}`)
  }
  const red = ctx.v2.redTeam
  if (stage.key === 'r1' && red && red.questionId === qid && !red.failed) events.push(`红队：${shortName(red.memberName)}站在反方攻击`)
  if (stage.key === 'r2') {
    const cited = citedUpTo(ctx, qid, stageIndex)
    for (const c of ctx.checkList) if (cited.has(c.factId)) events.push(`核验：${c.factId} ${checkLabel(c).label}`)
  }
  if (stage.key === 'informed') events.push('对照上一版的判断')
  if (!events.length) events.push(stage.key === 'r2' ? '补证后再估' : '只看到匿名分布')
  return events
}

function evolution(ctx) {
  const qids = [...ctx.questions.keys()]
  return {
    stages: ctx.stages.map(s => s.label),
    rows: qids.map(qid => {
      const isOutcome = qid === ctx.outcomeId
      const split = ctx.stages.map(s => new Set(ctx.active.map(m => ctx.choiceOf(s, m, qid)?.optionId).filter(Boolean)).size > 1)
      const path = !isOutcome && new Set(split).size > 1 ? split.map(x => x ? '分歧' : '一致').join(' → ') : ''
      return {
        qid, title: isOutcome ? '合议概率' : ctx.questions.get(qid)?.title || '', outcome: isOutcome, path,
        cells: ctx.stages.map(s => isOutcome ? outcomeCell(ctx, s) : optionCell(ctx, s, qid)),
        events: ctx.stages.slice(1).map((s, i) => eventsBefore(ctx, i + 1, qid))
      }
    })
  }
}

function optionCell(ctx, stage, qid) {
  const groups = new Map()
  for (const m of ctx.active) {
    const c = ctx.choiceOf(stage, m, qid)
    if (!c?.optionId) continue
    if (!groups.has(c.optionId)) groups.set(c.optionId, [])
    groups.get(c.optionId).push(shortName(m))
  }
  return { split: groups.size > 1, groups: [...groups].map(([id, names]) => ({ label: ctx.optionText(qid, id), names })) }
}

function outcomeCell(ctx, stage) {
  const dists = ctx.active.map(m => ctx.choiceOf(stage, m, ctx.outcomeId)?.probabilities).filter(Boolean)
  if (!dists.length) return { mean: null }
  return { mean: ctx.outcomeQuestion.options.map(o => dists.reduce((sum, p) => sum + Number(p[o.id] || 0), 0) / dists.length) }
}

/**
 * Places the program marks for a human to check. They are signals, not verdicts: "all changes went to one other
 * member" does not prove herding. Each carries the stage after which it becomes knowable, for the live view.
 */
export function auditFlags(ctx) {
  const flags = []
  const { stages, active, choiceOf, optionText, title } = ctx
  const qids = [...ctx.questions.keys()]
  for (const a of ctx.v2.answers || []) {
    if (a.skipped) flags.push({ level: 'info', after: 'blind', member: a.memberName,
      text: `${a.memberName}全程没有作答（${plainFailure(a.reason)}），这场实际只有 ${active.length} 人。` })
  }
  for (let i = 1; i < stages.length; i++) {
    const prev = stages[i - 1]
    const cur = stages[i]
    for (const m of active) {
      const record = cur.list.find(x => x.memberName === m)
      if (!record || record.skipped) continue
      if (record.fallback) {
        const replyNote = rawRepliesOf(record) ? '原始回复已保存，可在议员轨迹中查看。'
          : '他这一轮原本的回复没有保存，看不到他想改什么。'
        flags.push({ level: 'warn', after: cur.key, member: m, text: `${m}的${cur.label}作答无效，沿用上一轮答案；${replyNote}` })
        continue
      }
      const moved = []
      for (const q of qids) {
        const a = choiceOf(cur, m, q)
        const b = choiceOf(prev, m, q)
        if (!a || !b) continue
        if (a.probabilities && b.probabilities && ctx.outcomeQuestion) {
          const shift = cumulativeShiftPp(ctx.outcomeQuestion.options, b.probabilities, a.probabilities)
          if (shift >= OUTCOME_SHIFT_NEEDS_REASON && !a.changeReason) {
            flags.push({ level: 'warn', after: cur.key, member: m, qid: q, text: `${m}在${cur.label}把结果题移动了 ${shift} 个百分点，没写理由。` })
          }
        } else if (a.optionId && b.optionId && a.optionId !== b.optionId) {
          moved.push({ q, to: a.optionId })
          if (!a.changeReason) {
            flags.push({ level: 'warn', after: cur.key, member: m, qid: q,
              text: `${m}在${cur.label}把「${title(q)}」从「${optionText(q, b.optionId)}」改成「${optionText(q, a.optionId)}」，没写理由。` })
          }
        }
      }
      if (moved.length >= 2) {
        const other = active.find(o => o !== m && moved.every(x => choiceOf(prev, o, x.q)?.optionId === x.to))
        if (other) {
          flags.push({ level: 'warn', after: cur.key, member: m, text: `${m}在${cur.label}的 ${moved.length} 处改判，全部改成了${other}上一轮的选项`
            + (active.length === 2 ? '；两人会议里，匿名分布等于告诉了他对方选什么' : '') + '。是被说服还是跟随，要看他的改判理由。' })
        }
      }
    }
  }
  for (const q of qids) {
    if (q === ctx.outcomeId) continue
    const split = stages.map(s => new Set(active.map(m => choiceOf(s, m, q)?.optionId).filter(Boolean)).size > 1)
    const i = split.indexOf(true)
    const j = i < 0 ? -1 : split.indexOf(false, i + 1)
    const k = j < 0 ? -1 : split.indexOf(true, j + 1)
    if (i >= 0 && j > i && k > j) {
      flags.push({ level: 'warn', after: stages[k].key, qid: q,
        text: `「${title(q)}」从分歧到一致，又回到分歧（${stages[i].label} → ${stages[j].label} → ${stages[k].label}）。` })
    }
    const first = stages[0]
    const last = stages[stages.length - 1]
    for (let x = 0; x < active.length; x++) {
      for (let y = x + 1; y < active.length; y++) {
        const [m1, m2] = [active[x], active[y]]
        const f1 = choiceOf(first, m1, q)?.optionId
        const f2 = choiceOf(first, m2, q)?.optionId
        const l1 = choiceOf(last, m1, q)?.optionId
        const l2 = choiceOf(last, m2, q)?.optionId
        if (f1 && f2 && f1 !== f2 && l1 === f2 && l2 === f1) {
          flags.push({ level: 'warn', after: last.key, qid: q, text: `${m1}和${m2}在「${title(q)}」上互换了立场：最后的分歧和一开始方向相反。` })
        }
      }
    }
  }
  // One flag per fact: a checked fact the source did not bear out, or a gap never verified, used as support.
  const cites = new Map()
  for (const s of stages) {
    for (const m of active) {
      for (const q of qids) {
        for (const r of choiceOf(s, m, q)?.reasons || []) {
          for (const id of r.factIds || []) {
            const c = ctx.checks.get(id)
            const f = ctx.facts.get(id)
            if (r.use === '反驳' || !((c && BAD_CHECK.has(c.status)) || f?.tier === 'G')) continue
            if (!cites.has(id)) cites.set(id, { members: new Set(), where: new Set(), after: s.key })
            cites.get(id).members.add(m)
            cites.get(id).where.add(`${shortName(m)}·${q === ctx.outcomeId ? '结果题' : q}`)
          }
        }
      }
    }
  }
  for (const [id, use] of cites) {
    const c = ctx.checks.get(id)
    const f = ctx.facts.get(id)
    const where = [...use.where].join('、')
    const member = use.members.size === 1 ? [...use.members][0] : undefined
    if (f?.tier !== 'G') {
      flags.push({ level: 'bad', after: use.after, member, text: `${id} 回原文核验「${checkLabel(c).label}」，却被当作依据引用：${where}。` })
    } else {
      flags.push({ level: 'warn', after: use.after, member, text: `${id} 是一直没能核实的缺口${c ? `（回原文也「${checkLabel(c).label}」）` : ''}，却被当作依据引用：${where}。` })
    }
  }
  const numbers = c => new Set((`${c.quote || ''} ${c.statement || ''} ${ctx.facts.get(c.factId)?.statement || ''}`.match(/\d+\.\d+/g) || []))
  for (let x = 0; x < ctx.checkList.length; x++) {
    for (let y = x + 1; y < ctx.checkList.length; y++) {
      const [a, b] = [ctx.checkList[x], ctx.checkList[y]]
      if (!((a.status === 'VERIFIED' && BAD_CHECK.has(b.status)) || (b.status === 'VERIFIED' && BAD_CHECK.has(a.status)))) continue
      const shared = [...numbers(a)].filter(n => numbers(b).has(n))
      if (shared.length) {
        flags.push({ level: 'bad', after: 'checks',
          text: `${a.factId} 和 ${b.factId} 的原文里都是 ${shared[0]}，核验却一个「${checkLabel(a).label}」、一个「${checkLabel(b).label}」。哪边的结论靠的是哪一条，值得你看一眼。` })
      }
    }
  }
  return flags
}

function examView(e) {
  return {
    qid: e.questionId, title: e.title, failed: Boolean(e.failed),
    askerName: e.a?.memberName || '', askerOption: e.a?.optionLabel || '',
    responderName: e.b?.memberName || '', responderOption: e.b?.optionLabel || '',
    question: e.question || '', stance: e.stance || (String(e.reply || '').match(/^【(.*?)】/) || [])[1] || '',
    reply: String(e.reply || '').replace(/^【.*?】/, '')
  }
}

function track(ctx, member, loadReestimateInput) {
  const items = []
  const blind = (ctx.v2.answers || []).find(a => a.memberName === member)
  if (!blind || blind.skipped) return [{ title: '没有作答', kind: 'warn', line: plainFailure(blind?.reason),
    rawReplies: rawRepliesOf(blind) }]
  const research = (ctx.v2.research || []).find(r => r.memberName === member)
  if (research) {
    const qs = research.rounds.flatMap(x => x.questions || [])
    items.push({ title: '自主取证', kind: 'event', line: `问了 ${qs.length} 题，新查 ${qs.filter(q => q.searched).length}，复用已有资料 ${qs.filter(q => q.reused).length}`,
      questions: qs.map(q => ({ text: stripTags(q.question), facts: q.searched || q.reused || q.leads || [] })) })
  } else if (ctx.v2.review) {
    items.push({ title: '自主取证', kind: 'event', line: '复议不另做取证，沿用上一版的资料和新情况' })
  }
  const qids = [...ctx.questions.keys()]
  const myChecks = upTo => {
    const cited = new Set()
    for (const s of ctx.stages.slice(0, upTo)) {
      for (const q of qids) for (const r of ctx.choiceOf(s, member, q)?.reasons || []) for (const id of r.factIds || []) cited.add(id)
    }
    return ctx.checkList.filter(c => cited.has(c.factId)).map(c => ({ factId: c.factId, ...checkLabel(c), explanation: c.explanation || '' }))
  }
  let checksShown = false
  ctx.stages.forEach((s, i) => {
    if (s.key === 'r1') {
      const exams = (ctx.v2.crossExams || []).filter(e => e.a?.memberName === member || e.b?.memberName === member).map(examView)
      if (exams.length) items.push({ title: '参与交锋', kind: 'event', line: `${exams.length} 次`, exams })
      const red = ctx.v2.redTeam
      if (red?.memberName === member && !red.failed) items.push({ title: '写红队', kind: 'event', line: `攻击「${red.title}：${red.optionLabel}」`, text: red.argument || '' })
    }
    if (s.key === 'r2') {
      const checks = myChecks(i)
      if (checks.length) items.push({ title: '他引用的事实被回原文核验', kind: 'event', line: `${checks.length} 条`, checks })
      checksShown = true
    }
    const record = s.list.find(x => x.memberName === member)
    if (!record) return
    const prev = i ? ctx.stages[i - 1] : null
    const lines = qids.map(q => {
      const a = ctx.choiceOf(s, member, q)
      if (!a) return null
      const b = prev ? ctx.choiceOf(prev, member, q) : null
      const line = { qid: q, title: q === ctx.outcomeId ? '结果题' : `${q} ${ctx.questions.get(q)?.title || ''}`,
        reasons: reasonsOf(a.reasons), falsifier: a.falsifier || '', changed: false, changeReason: '' }
      if (a.probabilities && ctx.outcomeQuestion) {
        const shift = b?.probabilities ? cumulativeShiftPp(ctx.outcomeQuestion.options, b.probabilities, a.probabilities) : 0
        Object.assign(line, { probabilities: ctx.outcomeQuestion.options.map(o => Number(a.probabilities[o.id] || 0)),
          changed: shift >= OUTCOME_SHIFT_RECORDED, shift })
      } else {
        Object.assign(line, { answer: ctx.optionText(q, a.optionId),
          changed: Boolean(b?.optionId && a.optionId && b.optionId !== a.optionId), from: b ? ctx.optionText(q, b.optionId) : '' })
      }
      if (line.changed && !record.fallback) line.changeReason = a.changeReason || ''
      return line
    }).filter(Boolean)
    const rawReplies = record.fallback || record.skipped ? rawRepliesOf(record) : null
    items.push({ title: s.label, kind: record.fallback ? 'warn' : 'stage', fallback: Boolean(record.fallback),
      line: record.fallback ? `作答无效，沿用上一轮答案；${rawReplies ? '原始回复见下方' : '原本的回复没有保存'}` : '',
      lines, rawReplies,
      ...(!record.skipped && ['r1', 'r2'].includes(s.key) ? { materials: reestimateMaterials(
        ctx.meeting.id ?? ctx.meeting.meetingId, record.memberId, s.key === 'r1' ? 1 : 2, loadReestimateInput) } : {}) })
  })
  if (!checksShown) {
    const checks = myChecks(ctx.stages.length)
    if (checks.length) items.push({ title: '他引用的事实被回原文核验', kind: 'event', line: `${checks.length} 条`, checks })
  }
  return items
}

function processSteps(ctx) {
  const { v2, card, result } = ctx
  const steps = []
  const base = (v2.facts || []).filter(f => !f.askedBy)
  const byTier = list => ['F', 'L', 'G'].map(t => `${TIER_NAMES[t]} ${list.filter(f => f.tier === t).length}`).join(' · ')
  const blindByName = new Map((v2.answers || []).map(a => [a.memberName, a]))
  const firstByName = new Map(((v2.informedAnswers || []).length ? v2.informedAnswers : v2.answers || []).map(a => [a.memberName, a]))
  steps.push({ key: 'card', title: '问题卡', line: `${(card.subQuestions || []).length} 道子问题${ctx.outcomeQuestion ? ' + 结果题' : ''}`,
    questions: (card.subQuestions || []).map(q => ({ id: q.id, title: q.title, options: (q.options || []).map(o => o.label) })) })
  steps.push({ key: 'base', title: '共享底稿', line: `${base.length} 条：${byTier(base)}` })
  if (v2.review) {
    steps.push({ key: 'research', title: '议员自主取证', line: '复议不另做取证，沿用上一版的资料和新情况' })
  } else {
    steps.push({ key: 'research', title: '议员自主取证', line: `${(v2.research || []).length} 位议员取证`,
      members: (v2.research || []).map(r => {
        const qs = r.rounds.flatMap(x => x.questions || [])
        return { name: r.memberName, line: `问了 ${qs.length} 题，新查 ${qs.filter(q => q.searched).length}，复用已有资料 ${qs.filter(q => q.reused).length}`,
          questions: qs.map(q => ({ text: stripTags(q.question), facts: q.searched || q.reused || q.leads || [] })) }
      }) })
  }
  steps.push({ key: 'answers', title: '背靠背作答', line: `${(v2.answers || []).filter(a => !a.skipped).length} 人作答，互相看不到`,
    members: (v2.answers || []).map(a => ({ name: a.memberName, failed: Boolean(a.skipped),
      line: a.skipped ? plainFailure(a.reason) : (a.answers || []).filter(x => x.optionId).map(x => `${x.questionId} ${ctx.optionText(x.questionId, x.optionId)}`).join(' · ') })) })
  if ((v2.informedAnswers || []).length) {
    steps.push({ key: 'informed', title: '对照上一版', line: '每人对照自己上一版的判断定稿',
      members: v2.informedAnswers.map(a => ({ name: a.memberName, lines: changeLines(ctx, a, blindByName.get(a.memberName)) })) })
  }
  const exams = (v2.crossExams || []).map(examView)
  steps.push({ key: 'debate', title: '交锋', line: exams.length ? `${exams.length} 组质询与回应` : '没有需要交锋的分歧', exams })
  if (v2.redTeam) {
    steps.push({ key: 'red', title: '红队', line: v2.redTeam.failed ? '红队没能完成'
      : `攻击「${v2.redTeam.title}：${v2.redTeam.optionLabel}」，由 ${v2.redTeam.memberName} 站在反方`, text: v2.redTeam.argument || '' })
  }
  steps.push({ key: 'reestimate', title: '匿名再估', line: '看到匿名分布、交锋和红队后重新作答',
    members: (v2.finalAnswers || []).map(f => ({ name: f.memberName,
      lines: f.skipped ? ['未参加'] : f.fallback ? ['再估无效，沿用首轮答案'] : changeLines(ctx, f, firstByName.get(f.memberName)) })) })
  if (ctx.checkList.length) {
    steps.push({ key: 'checks', title: '原文核验', line: `${ctx.checkList.length} 条被引用的事实回原文核对`,
      checks: ctx.checkList.map(c => ({ factId: c.factId, ...checkLabel(c), explanation: c.explanation || '' })) })
  }
  if (result.loops === 2) {
    const round1 = new Map((v2.finalAnswers || []).map(a => [a.memberName, a]))
    steps.push({ key: 'round2', title: '第二轮：补证后再交锋、再估', line: '有分歧补到了新证据，再跑一轮', round2: true,
      exams: (v2.secondCrossExams || []).map(examView),
      members: (v2.secondFinalAnswers || []).map(f => ({ name: f.memberName,
        lines: f.skipped ? ['未参加'] : f.fallback ? ['再估无效，沿用第 1 轮答案（第 1 轮的改判仍然有效）'] : changeLines(ctx, f, round1.get(f.memberName)) })) })
  }
  steps.push({ key: 'summary', title: '程序汇总', line: `${(result.conclusions || []).length} 条结论、${(result.disputes || []).length} 条分歧，按人数由程序算出，不经模型` })
  return steps
}

function evidence(ctx) {
  return (ctx.v2.facts || []).map(f => factView(ctx, f.id))
}
