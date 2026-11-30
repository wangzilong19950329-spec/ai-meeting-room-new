import { auditFlags, changeLines, CHECK_LABELS, factView, plainFailure, roundtableContext } from './reportView.mjs'
import { interventionView } from './roundtableV2View.mjs'
import { rawRepliesOf, reestimateMaterials } from './reestimateAudit.mjs'

const PHASE_LABELS = {
  card: '问题卡', base: '共享底稿取证', research: '自主取证', blind: '背靠背作答', informed: '对照上一版',
  debate: '交锋与红队', r1: '匿名再估', checks: '原文核验', r2: '第二轮交锋与再估', end: '已结束'
}
const stripTags = text => String(text || '').replace(/^【.*?】【.*?】/, '')
const memberName = record => record.memberName || '议员'

/** Stored records in phase order; unfinished work is shown only when a research checkpoint names it. */
export function buildRoundtableV2Live(v2, meeting, { modelNames = {}, loadReestimateInput } = {}) {
  v2 = v2 || {}
  meeting = meeting || {}
  const ctx = roundtableContext(v2, meeting)
  const status = meetingStatus(meeting)
  const cardGate = v2.cardGate?.enabled ? { ...v2.cardGate, card: v2.issueCard,
    pending: Boolean(v2.cardGate.pending && v2.issueCard && !v2.cardGate.confirmedAt) } : null
  if (cardGate?.pending) status.label = '等你确认问题卡'
  const canChallengeReason = !['finished', 'cancelled'].includes(status.state)
  const models = new Map((meeting.members || []).map(m => [m.memberName, modelNames[m.modelType] || m.modelType || '']))
  const events = []
  const add = event => events.push({ ...event, model: models.get(event.actor) || '' })

  if (v2.issueCard) {
    add({ kind: 'card', actor: '主持人', tag: '问题卡', phase: 'card',
      text: `生成问题卡：${(ctx.card.subQuestions || []).length} 道子问题${ctx.outcomeQuestion ? '，外加一道结果题' : ''}`,
      detail: [...(ctx.card.subQuestions || []), ...(ctx.outcomeQuestion ? [ctx.outcomeQuestion] : [])]
        .map(q => `${q.id} ${q.title}\n${(q.options || []).map(o => `${o.id} ${o.label}`).join(' / ')}`).join('\n\n') })
    if (cardGate?.pending) add({ kind: 'gate', actor: '等你确认', tag: '确认问题卡', phase: 'card',
      text: '问题卡待确认，确认后开始取证' })
    else if (cardGate?.confirmedAt) add({ kind: 'card-confirmed', actor: '你', tag: '确认问题卡', phase: 'card',
      text: `你确认了问题卡，修改了 ${cardGate.changeCount || 0} 处。` })
  }
  for (const fact of (v2.facts || []).filter(f => !f.askedBy)) {
    add({ kind: 'search', actor: '程序', tag: '共享底稿', phase: 'base',
      text: stripTags(fact.question || fact.statement), facts: [fact.id] })
  }

  // Research can exist before there is any answer, including after a process restart.
  for (const research of v2.research || []) {
    const actor = memberName(research)
    const rounds = research.rounds || []
    const done = rounds.reduce((sum, r) => sum + (r.questions || []).length, 0)
    const planned = done + rounds.reduce((sum, r) => sum + (r.pending || []).length, 0)
    if (rounds.length) add({ kind: 'plan', actor, memberId: research.memberId, tag: '列出要查的题', phase: 'research',
      text: `已列出 ${planned} 道题（分 ${rounds.length} 轮提出），已完成 ${done} 道` })
    for (const round of rounds) {
      const questions = round.questions || []
      const inProgress = Boolean(research.inProgress && Object.hasOwn(round, 'pending'))
      questions.forEach((q, index) => {
        const kind = q.searched ? 'search' : q.reused ? 'reuse' : 'lead'
        const tag = q.independentOf?.length ? '独立复搜' : { search: '取证', reuse: '复用', lead: '低置信线索' }[kind]
        add({ kind, actor, phase: 'research', tag: `${tag} ${index + 1}/${questions.length + (round.pending || []).length}`,
          text: stripTags(q.question), facts: [...(q.searched || q.reused || q.leads || [])],
          memberId: research.memberId, round: round.round, question: index + 1, inProgress,
          detail: q.independentOf?.length ? `已有线索 ${q.independentOf.join('、')}，本题另行搜索核实。` : '' })
      })
    }
    if (research.inProgress) {
      const current = rounds.find(r => Object.hasOwn(r, 'pending'))
      if (current) {
        const completed = (current.questions || []).length
        const pending = current.pending || []
        add({ kind: 'progress', actor, phase: 'research', tag: `第 ${current.round} 轮取证进度`, round: current.round,
          text: `第 ${current.round} 轮已完成 ${completed}/${completed + pending.length} 道，还剩 ${pending.length} 道`
            + (pending.length ? `\n待查问题：\n${pending.map(stripTags).join('\n')}` : '，本轮问题已处理完毕。') })
      } else {
        add({ kind: 'progress', actor, phase: 'research', tag: '取证进度', text: `已完成 ${done} 道，等待下一轮取证计划。` })
      }
    }
  }

  const answerEvents = (records, phase, kind, previous = []) => {
    for (const record of records || []) {
      const skipped = Boolean(record.skipped)
      const reasons = (record.answers || []).filter(a => (a.reasons || []).some(r => r.text?.trim()))
      const targets = reasons.map(a => ({ type: 'CHALLENGE', targetMemberId: record.memberId, targetName: memberName(record),
        target: { stage: phase, questionId: a.questionId, quote: a.reasons.map(r => r.text).filter(Boolean).join('\n') } }))
      const before = previous.find(a => a.memberName === record.memberName)
      const rawReplies = record.fallback || skipped ? rawRepliesOf(record) : null
      const fallback = phase === 'r2' ? `再估作答无效，沿用第 1 轮答案；${rawReplies ? '原始回复见下方' : '原本的回复没有保存'}`
        : phase === 'informed' ? '对照作答无效，沿用盲答' : '再估作答无效，沿用首轮答案'
      add({ kind: skipped ? 'fail' : kind, actor: memberName(record), memberId: record.memberId, phase,
        tag: skipped ? `${PHASE_LABELS[phase]} · 未参加` : PHASE_LABELS[phase],
        text: skipped ? plainFailure(record.reason) || '未参加本阶段作答'
          : record.fallback ? fallback : phase === 'blind' ? choices(ctx, record)
            : changeLines(ctx, record, before).join('\n'),
        detail: skipped ? '' : answerDetail(ctx, record),
        rawReplies,
        ...(kind === 'reestimate' && !skipped ? { materials: reestimateMaterials(
          meeting.id ?? meeting.meetingId, record.memberId, phase === 'r1' ? 1 : 2, loadReestimateInput) } : {}),
        facts: [...new Set((record.answers || []).flatMap(a => (a.reasons || []).flatMap(r => r.factIds || [])))],
        ...(canChallengeReason && !skipped && !record.fallback && targets.length
          ? { challenge: targets[0], challenges: targets } : {}) })
    }
  }
  answerEvents(v2.answers, 'blind', 'answer')
  answerEvents(v2.informedAnswers, 'informed', 'informed', v2.answers || [])
  const exams = (records, phase) => {
    for (const exam of records || []) {
      add({ kind: 'ask', actor: exam.a?.memberName || '议员', memberId: exam.a?.memberId, questionId: exam.questionId,
        tag: `质询${exam.b?.memberName ? ` ${exam.b.memberName}` : ''}`, phase,
        text: `${exam.questionId || ''} ${exam.title || ''}：${exam.failed ? '质询没能完成' : exam.question || ''}` })
      if (!exam.failed && !exam.replyFailed && exam.reply?.trim()) add({ kind: 'reply', actor: exam.b?.memberName || '议员', phase,
        memberId: exam.b?.memberId, questionId: exam.questionId,
        tag: exam.stance ? `回应：${exam.stance}` : '回应', text: String(exam.reply).replace(/^【.*?】/, ''),
        ...(canChallengeReason ? { challenge: { type: 'CHALLENGE', targetMemberId: exam.b?.memberId, targetName: exam.b?.memberName,
          target: { stage: 'cross-exam', questionId: exam.questionId, round: phase === 'r2' ? 2 : 1, quote: exam.reply } } } : {}) })
    }
  }
  exams(v2.crossExams, 'debate')
  if (v2.redTeam) {
    const red = v2.redTeam
    add({ kind: 'red', actor: memberName(red), tag: '红队', phase: 'debate',
      text: red.failed ? '红队没能完成' : `攻击共识「${red.title || ''}：${red.optionLabel || ''}」：${red.argument || ''}` })
  }
  answerEvents(v2.finalAnswers, 'r1', 'reestimate', v2.informedAnswers?.length ? v2.informedAnswers : v2.answers || [])
  for (const check of ctx.checkList) {
    add({ kind: 'check', actor: '程序', tag: `原文核验：${CHECK_LABELS[check.status]?.[0] || check.status || '未能核验'}`,
      phase: 'checks', text: check.explanation || '', facts: [check.factId],
      detail: [check.quote ? `原文：${check.quote}` : '', check.sourceUrl || ''].filter(Boolean).join('\n') })
  }
  // Round 2 is visible as it arrives, before the final summary records the number of loops.
  exams(v2.secondCrossExams, 'r2')
  answerEvents(v2.secondFinalAnswers, 'r2', 'reestimate', v2.finalAnswers || [])
  if (v2.result) add({ kind: 'summary', actor: '程序', tag: '汇总', phase: 'end',
    text: `${(v2.result.conclusions || []).length} 条结论、${(v2.result.disputes || []).length} 条分歧，按人数由程序算出。` })

  const current = cardGate?.pending ? '等你确认问题卡' : currentStep(v2, status, events)
  // Resolve all anchors before inserting, so record order cannot move an intervention to another question.
  const insertions = new Map()
  const insert = (boundary, event) => {
    const at = interventionAnchor(events, boundary)
    if (!insertions.has(at)) insertions.set(at, [])
    insertions.get(at).push(event)
  }
  for (const item of v2.interventions || []) {
    if (['CHALLENGE_FACT', 'CHALLENGE'].includes(item.type)) {
      if (item.status === 'QUEUED') continue
      const submitted = item.submittedAtBoundary || { phase: events.at(-1)?.phase || 'card' }
      const applied = item.appliedAtBoundary || submitted
      const row = interventionView(item)
      insert(submitted, { kind: 'intervention', actor: '你', model: '', phase: submitted.phase,
        tag: `${row.typeLabel} · 已提交`, text: row.content,
        round: submitted.round, researchActor: submitted.phase === 'research' ? submitted.memberName : null })
      insert(applied, { kind: 'intervention-result', actor: item.type === 'CHALLENGE_FACT' ? '程序' : item.targetName || '议员',
        phase: applied.phase, tag: `${row.typeLabel} · ${row.statusLabel}`, text: row.resultText,
        facts: item.factId ? [item.factId] : [], round: applied.round,
        researchActor: applied.phase === 'research' ? applied.memberName : null })
      continue
    }
    if (item.status !== 'APPLIED' || !['FACT', 'SEARCH'].includes(item.type)) continue
    const boundary = item.appliedAtBoundary || { phase: item.stage === '议员作答之前' ? 'base' : 'blind' }
    insert(boundary, interventionEvent(item, boundary.phase))
  }
  for (const [at, additions] of [...insertions].sort((a, b) => b[0] - a[0])) events.splice(at + 1, 0, ...additions)
  if (status.state === 'paused' && !cardGate?.pending) add({ kind: 'pause', actor: '会议', tag: status.label,
    phase: events.at(-1)?.phase || 'card', text: status.reason || '手动暂停，没有记录原因' })
  for (const item of v2.interventions || []) {
    if (item.status === 'QUEUED') add(interventionEvent(item, events.at(-1)?.phase || 'card'))
  }
  return { status, events, current, cardGate, flags: auditFlags(ctx), tierOf: ctx.tierOf, fact: id => factView(ctx, id) }
}

function interventionEvent(item, phase) {
  const row = interventionView(item)
  const boundary = item.appliedAtBoundary
  return { kind: 'intervention', actor: '你', model: '', phase, tag: `${row.typeLabel} · ${row.statusLabel}`,
    text: row.content, detail: row.resultText, facts: row.applied ? item.factIds || [] : [],
    round: boundary?.round, researchActor: phase === 'research' ? boundary?.memberName : null }
}

function interventionAnchor(events, boundary) {
  const before = boundary.beforeKind ? events.findIndex(e => e.phase === boundary.phase
    && [boundary.beforeKind, 'fail'].includes(e.kind)) : -1
  const at = events.findLastIndex((event, index) => {
    if (event.phase !== boundary.phase || (before >= 0 && index >= before)) return false
    if (boundary.afterKind && event.kind !== boundary.afterKind) return false
    if (boundary.questionId && event.questionId !== boundary.questionId) return false
    if (boundary.memberId != null && event.memberId != null) {
      if (event.memberId !== boundary.memberId) return false
    } else if (boundary.memberName && event.actor !== boundary.memberName) return false
    if (boundary.phase !== 'research') return true
    return boundary.question == null ? event.kind === 'plan'
      : event.round === boundary.round && event.question === boundary.question
  })
  if (at >= 0) return at
  const phases = Object.keys(PHASE_LABELS)
  return events.findLastIndex(event => phases.indexOf(event.phase) < phases.indexOf(boundary.phase))
}

function meetingStatus(meeting) {
  const state = { 0: 'created', 1: 'running', 2: 'finished', 3: 'finished', 4: 'finished', 5: 'paused', 6: 'running', 7: 'cancelled' }[meeting.status] || 'created'
  const reason = state === 'paused' ? meeting.workflow?.blockedReason || '' : ''
  const label = { created: '未开始', running: '进行中', paused: reason ? '已暂停' : '手动暂停', finished: '已结束', cancelled: '已取消' }[state]
  return { state, label, reason }
}

function choices(ctx, record) {
  return (record.answers || []).map(a => a.probabilities && ctx.outcomeQuestion
    ? `结果题：${(ctx.outcomeQuestion.options || []).map(o => `${o.label} ${Math.round(Number(a.probabilities[o.id] || 0) * 100)}%`).join(' / ')}`
    : `${a.questionId} ${ctx.optionText(a.questionId, a.optionId) || '未记录选项'}`).join(' · ')
}

function answerDetail(ctx, record) {
  return (record.answers || []).map(a => [
    `${a.questionId} ${ctx.title(a.questionId)}`,
    ...(a.reasons || []).map(r => `${r.use === '反驳' ? '反驳：' : ''}${r.text || ''}${r.factIds?.length ? `（${r.factIds.join('、')}）` : ''}`),
    a.falsifier ? `什么情况会推翻：${a.falsifier}` : '', a.changeReason ? `改判理由：${a.changeReason}` : ''
  ].filter(Boolean).join('\n')).join('\n\n')
}

function currentStep(v2, status, events) {
  if (status.state === 'finished') return '已结束'
  if (status.state === 'created') return '等待开始'
  const progress = events.find(e => e.kind === 'progress')
  if (progress) return `${progress.actor} · 自主取证${progress.round ? ` · 第 ${progress.round} 轮` : ' · 等待下一轮计划'}`
  const last = events.at(-1)
  if (last) return `${PHASE_LABELS[last.phase]}${last.model ? ` · ${last.actor}` : ''}`
  return status.state === 'cancelled' ? '已取消' : v2.issueCard ? '共享底稿取证' : '主持人拟定问题卡'
}

/**
 * Folds long runs of the stream for reading: the shared fact base becomes one group, each member's question lines
 * one group per round. A group is open while its stage is still going. Keys come from where a group starts, so a
 * reader's open groups stay open as polling appends records.
 */
export function groupLiveStream(events) {
  const items = []
  for (const [index, event] of events.entries()) {
    if (event.phase === 'base' && event.kind === 'search' && event.actor === '程序') {
      let group = items.at(-1)
      if (!group?.base) {
        group = { key: `base:${index}`, base: true, events: [], count: 0, open: true }
        items.push(group)
      }
      group.events.push(event)
      group.count++
      continue
    }
    if (event.phase === 'research' && event.round != null
      && (['search', 'reuse', 'lead'].includes(event.kind) || event.researchActor)) {
      const actor = event.researchActor || event.actor
      const key = `research:${actor}:${event.round}`
      let group = items.at(-1)
      if (group?.key !== key) {
        group = { key, actor, round: event.round, inProgress: Boolean(event.inProgress), events: [], questions: 0 }
        items.push(group)
      }
      group.events.push(event)
      group.inProgress ||= Boolean(event.inProgress)
      if (['search', 'reuse', 'lead'].includes(event.kind)) group.questions++
      continue
    }
    items.push({ key: `event:${event.phase}:${event.kind}:${event.actor}:${index}`, event })
  }
  // The base is still being gathered only while nothing after it has been recorded.
  const lastBase = items.findLastIndex(item => item.base)
  for (const [i, item] of items.entries()) {
    if (item.base) item.open = i === lastBase && items.slice(i + 1).every(next => next.event?.kind === 'pause')
    if (item.round != null) item.open = item.inProgress
  }
  return items
}
