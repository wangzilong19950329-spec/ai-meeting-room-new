import { SOURCE_CHECK_LABELS, gapReasonLabel, questionIndex } from './roundtableV2View.mjs'

const REJECTED_CHECKS = new Set(['CONTRADICTED', 'EVENT_NOT_FOUND', 'NOT_FOUND', 'PARTIAL'])
const CSV_COLUMNS = ['类型', '对象', '否定方式', '结论', '内容', '说明', '原文摘录', '出处', '涉及议员', '影响的题', '人工核对', '核对备注']
const MARK_LABELS = { CONFIRMED: '已确认否定', RESTORED: '已恢复' }

/**
 * Everything the meeting set aside, so a person can check afterwards that nothing right was thrown away: facts the
 * search or the original did not back, choices members dropped, challenges that did not land or never ran, a red-team
 * case nobody acted on, and interventions left unhandled. One row per fact or argument; each step that set it aside
 * is kept in order, and the row shows the last one. A person's latest mark on a row is its review; a mark whose row
 * the ledger no longer has is kept apart rather than dropped.
 */
export function buildRejectedLedger(v2) {
  if (!v2?.issueCard) return null
  const questions = questionIndex(v2.issueCard, v2.outcomeQuestion)
  const order = [...questions.keys()]
  const rows = new Map()
  const add = (key, fields, step) => {
    const row = rows.get(key) || { key, ...fields, steps: [] }
    row.steps.push(step)
    rows.set(key, row)
  }
  addEvidence(v2, questions, add)
  addArguments(v2, questions, add)
  const marks = marksByKey(v2.ledgerMarks)
  const list = [...rows.values()].map(row => finish(row, order, marks.get(row.key) || []))
  const evidence = list.filter(row => row.kind === '证据')
  const argument = list.filter(row => row.kind === '论点')
  const orphanMarks = [...marks.entries()].filter(([key]) => !rows.has(key))
    .map(([key, history]) => ({ key, ...history[history.length - 1], snapshot: history[history.length - 1].snapshot || null }))
  const marked = (status) => list.filter(row => row.mark?.status === status).length
  return {
    rows: [...evidence, ...argument],
    orphanMarks,
    counts: {
      evidence: evidence.length,
      argument: argument.length,
      marks: { confirmed: marked('CONFIRMED'), restored: marked('RESTORED'), unmarked: list.filter(row => !row.mark).length }
    }
  }
}

function marksByKey(marks) {
  const byKey = new Map()
  for (const mark of marks || []) {
    if (!mark?.key || !MARK_LABELS[mark.status]) continue
    if (!byKey.has(mark.key)) byKey.set(mark.key, [])
    byKey.get(mark.key).push({
      status: mark.status, label: MARK_LABELS[mark.status], note: mark.note || '', markedAt: mark.markedAt || '',
      snapshot: mark.snapshot
    })
  }
  return byKey
}

function addEvidence(v2, questions, add) {
  const facts = allFacts(v2)
  const cited = citingQuestions(v2)
  const fields = (fact) => ({
    kind: '证据',
    subject: fact.id,
    claim: fact.originalStatement || (fact.tier === 'G' ? fact.question : fact.statement) || fact.question || '',
    who: fact.askedBy && fact.askedBy !== '你' ? fact.askedBy : '',
    questionIds: [...(cited.get(fact.id) || [])]
  })
  for (const fact of facts.values()) {
    if (fact.tier === 'G') add(`fact:${fact.id}`, fields(fact), { by: '审核搜索', verdict: gapReasonLabel(fact.reason), detail: '' })
  }
  // A member who cites a fact to rebut it does not accept it; the same reason repeated in a later round counts once.
  const rebutted = new Set()
  for (const list of [v2.answers, v2.finalAnswers, v2.secondFinalAnswers]) {
    for (const answer of list || []) {
      for (const item of answer.answers || []) {
        for (const reason of item.reasons || []) {
          if (reason.use !== '反驳') continue
          for (const id of reason.factIds || []) {
            const seen = `${id}|${answer.memberName}|${reason.text}`
            if (rebutted.has(seen)) continue
            rebutted.add(seen)
            add(`fact:${id}`, fields(facts.get(id) || { id }),
              { by: '议员反驳', verdict: '议员不采信', detail: reason.text || '', who: answer.memberName, questionId: item.questionId })
          }
        }
      }
    }
  }
  for (const check of v2.sourceCheck?.checks || []) {
    addAppeal(check, facts, cited, fields, add)
    if (!REJECTED_CHECKS.has(check.status)) continue
    const fact = facts.get(check.factId) || { id: check.factId }
    const said = check.status === 'CONTRADICTED' && check.statement ? `原文说法：${check.statement}` : ''
    add(`fact:${check.factId}`, fields(fact), {
      by: '原文核对',
      verdict: SOURCE_CHECK_LABELS[check.status],
      detail: [check.explanation, said].filter(Boolean).join('；'),
      quote: check.quote || '',
      sourceUrl: /^https?:\/\//i.test(check.sourceUrl || '') ? check.sourceUrl : '',
      publishedAt: check.publishedAt || ''
    })
    if (check.disputed) add(`fact:${check.factId}`, fields(fact), disputeStep(check))
  }
  for (const skipped of v2.sourceCheck?.notChecked || []) {
    add(`challenge:${skipped.factId}`, {
      kind: '论点',
      subject: `质疑 ${skipped.factId}`,
      claim: skipped.trigger || '',
      who: String(skipped.trigger || '').split('质疑：')[0],
      questionIds: [...(cited.get(skipped.factId) || [])]
    }, { by: '程序', verdict: '质疑未送核对', detail: skipped.why || '' })
  }
  ;(v2.interventions || []).forEach((item, index) => {
    if (item.status !== 'EXPIRED') return
    add(`intervention:${index}`, {
      kind: item.type === 'ASK' ? '论点' : '证据',
      subject: item.type === 'ASK' ? `你向「${item.targetName}」的提问` : '你的介入',
      claim: item.content || '',
      who: '你',
      questionIds: []
    }, { by: '你的介入', verdict: '会议结束未处理', detail: item.note || '' })
  })
}

const RECHECK_LABEL = (appeal) => SOURCE_CHECK_LABELS[appeal.recheck?.status] || appeal.recheck?.status || '未能核对'

function disputeStep(check) {
  return {
    by: '异议复核', verdict: '核对有争议',
    detail: `${(check.appeal?.reasons || []).join('；')}；复核：${RECHECK_LABEL(check.appeal || {})}，与第一次不一致`,
    who: (check.appeal?.by || []).join('、')
  }
}

/**
 * A disputed verdict on a fact the check did not reject is a dispute row of its own; an appeal the recheck did not
 * support, or could not settle, is the appealing members' argument set aside.
 */
function addAppeal(check, facts, cited, fields, add) {
  const appeal = check.appeal
  if (!appeal) return
  if (appeal.outcome === 'DISPUTED') {
    if (!REJECTED_CHECKS.has(check.status)) add(`fact:${check.factId}`, fields(facts.get(check.factId) || { id: check.factId }), disputeStep(check))
    return
  }
  add(`appeal:${check.factId}`, {
    kind: '论点',
    subject: `对 ${check.factId} 的异议`,
    claim: (appeal.reasons || []).join('；'),
    who: (appeal.by || []).join('、'),
    questionIds: [...(cited.get(check.factId) || [])]
  }, {
    by: '异议复核',
    verdict: appeal.outcome === 'UPHELD' ? '异议未成立' : '异议未能复核',
    detail: `复核：${RECHECK_LABEL(appeal)}` + (appeal.outcome === 'UPHELD' ? '，维持原结论' : '，原结论暂且保留')
  })
}

function addArguments(v2, questions, add) {
  const title = (id) => questions.get(id)?.title || id
  const label = (questionId, optionId) => questions.get(questionId)?.labels.get(optionId) || optionId
  const rounds = [
    { round: 1, exams: v2.crossExams || [], before: v2.answers || [], after: v2.finalAnswers || [] },
    { round: 2, exams: v2.secondCrossExams || [], before: v2.finalAnswers || [], after: v2.secondFinalAnswers || [] }
  ]
  for (const { round, exams, before, after } of rounds) {
    const finals = byMember(after)
    for (const exam of exams) {
      const asker = exam.a?.memberName || ''
      const responder = exam.b?.memberName || ''
      const key = `exam:${round}:${exam.questionId}:${asker}>${responder}`
      const fields = { kind: '论点', subject: `${asker}→${responder} · ${exam.questionId}`, who: asker, questionIds: [exam.questionId] }
      if (exam.failed) {
        add(key, { ...fields, claim: `${asker}对${responder}在「${title(exam.questionId)}」的质询（未发出）` },
          { by: '程序', verdict: '质询被作废', detail: exam.reason || '质询未能生成' })
        continue
      }
      const final = choiceOf(finals.get(responder), exam.questionId)
      if (!final) continue
      const conceded = exam.stance === '接受' || exam.stance === '部分接受'
      if (final === exam.b.optionId && conceded) {
        add(key, { ...choiceFields(exam.b, responder, exam.questionId, title), subject: fields.subject }, {
          by: '质询', verdict: exam.stance === '接受' ? '被质询者接受' : '被质询者部分接受',
          detail: `${asker}质询：${exam.question || ''}；${responder}回应：${exam.reply || ''}`
        })
      } else if (final === exam.b.optionId) {
        add(key, { ...fields, claim: exam.question || '' }, {
          by: '质询', verdict: '质询未被接受',
          detail: `${responder}回应：${exam.reply || '（无）'}；终答维持「${exam.b.optionLabel || label(exam.questionId, final)}」`
        })
      } else {
        add(`choice:${responder}:${exam.questionId}:${exam.b.optionId}`, choiceFields(exam.b, responder, exam.questionId, title),
          { by: '质询', verdict: '质询后改选', detail: `${asker}质询：${exam.question || ''}` })
      }
    }
    const firsts = byMember(before)
    for (const final of after) {
      if (final.skipped || final.fallback) continue
      const first = firsts.get(final.memberName)
      for (const item of final.answers || []) {
        const was = (first?.answers || []).find(answer => answer.questionId === item.questionId)
        if (!item.optionId || !was?.optionId || was.optionId === item.optionId) continue
        add(`choice:${final.memberName}:${item.questionId}:${was.optionId}`,
          choiceFields({ optionId: was.optionId, optionLabel: label(item.questionId, was.optionId), reasons: was.reasons },
            final.memberName, item.questionId, title),
          {
            by: '议员改选', verdict: '放弃原选择',
            detail: `改为「${label(item.questionId, item.optionId)}」` + (item.changeReason ? `：${item.changeReason}` : '')
          })
      }
    }
  }
  addRedTeam(v2, title, add)
}

function addRedTeam(v2, title, add) {
  const red = v2.redTeam
  if (!red) return
  const fields = { kind: '论点', subject: `红队 · ${red.questionId}`, who: red.memberName, questionIds: [red.questionId] }
  if (red.failed) {
    add(`redteam:${red.questionId}`, { ...fields, claim: `针对「${red.optionLabel}」的红队论证（未生成）` },
      { by: '程序', verdict: '红队论证被作废', detail: '红队论证含有资料里找不到来源的数字，重写后仍不合格' })
    return
  }
  const finals = byMember(v2.finalAnswers || [])
  if (!finals.size) return
  const held = (v2.answers || []).filter(answer => choiceOf(answer, red.questionId) === red.optionId)
  const moved = held.filter(answer => {
    const final = choiceOf(finals.get(answer.memberName), red.questionId)
    return final && final !== red.optionId
  })
  if (moved.length) return
  add(`redteam:${red.questionId}`, { ...fields, claim: red.argument || '' }, {
    by: '红队', verdict: '红队论证未被采纳',
    detail: `「${title(red.questionId)}」多数选「${red.optionLabel}」，再估后无人改选`
  })
}

function choiceFields(side, member, questionId, title) {
  const reasons = (side.reasons || []).map(reason => reason.text).filter(Boolean).join('；')
  return {
    kind: '论点',
    subject: `${member} · ${questionId}`,
    claim: `${title(questionId)}：选「${side.optionLabel}」` + (reasons ? `——${reasons}` : ''),
    who: member,
    questionIds: [questionId]
  }
}

function finish(row, order, history) {
  const last = row.steps[row.steps.length - 1]
  const detail = row.steps.length > 1
    ? row.steps.map(step => `${step.by}：${step.detail || step.verdict}`).join('；')
    : last.detail
  const evidenceStep = [...row.steps].reverse().find(step => step.quote || step.sourceUrl) || {}
  const who = [...new Set([row.who, ...row.steps.map(step => step.who)].flatMap(name => String(name || '').split('、')).filter(Boolean))]
  return {
    ...row,
    who: who.join('、'),
    by: last.by,
    verdict: last.verdict,
    detail,
    quote: evidenceStep.quote || '',
    sourceUrl: evidenceStep.sourceUrl || '',
    publishedAt: evidenceStep.publishedAt || '',
    questionIds: [...new Set([...row.questionIds, ...row.steps.map(step => step.questionId).filter(Boolean)])]
      .sort((a, b) => rank(order, a) - rank(order, b)),
    markHistory: history.map(({ snapshot, ...mark }) => mark),
    mark: history.length ? (({ snapshot, ...mark }) => mark)(history[history.length - 1]) : null
  }
}

function rank(order, id) {
  const at = order.indexOf(id)
  return at < 0 ? order.length : at
}

function allFacts(v2) {
  const facts = new Map()
  const lists = [v2.facts, v2.topUp?.added, ...(v2.research || []).map(record => record.facts)]
  for (const list of lists) for (const fact of list || []) if (fact?.id && !facts.has(fact.id)) facts.set(fact.id, fact)
  return facts
}

/** Questions whose reasons cite each fact, in any member's answer at any stage. */
function citingQuestions(v2) {
  const cited = new Map()
  for (const list of [v2.answers, v2.finalAnswers, v2.secondFinalAnswers]) {
    for (const answer of list || []) {
      for (const item of answer.answers || []) {
        for (const reason of item.reasons || []) {
          for (const id of reason.factIds || []) {
            if (!cited.has(id)) cited.set(id, new Set())
            cited.get(id).add(item.questionId)
          }
        }
      }
    }
  }
  return cited
}

function byMember(answers) {
  return new Map((answers || []).filter(answer => !answer.skipped).map(answer => [answer.memberName, answer]))
}

function choiceOf(answer, questionId) {
  return (answer?.answers || []).find(item => item.questionId === questionId)?.optionId || null
}

export function ledgerToCsv(ledger) {
  const lines = [CSV_COLUMNS.join(',')]
  for (const row of ledger.rows) {
    lines.push([row.kind, row.subject, row.by, row.verdict, row.claim, row.detail, row.quote, row.sourceUrl, row.who,
      row.questionIds.join(' '), row.mark?.label || '待核对', row.mark?.note || ''].map(csvField).join(','))
  }
  return lines.join('\r\n') + '\r\n'
}

function csvField(value) {
  const text = String(value ?? '')
  return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

export function ledgerToMarkdown(ledger, topic) {
  const out = [`# 被否定账本：${topic}`, '']
  for (const kind of ['证据', '论点']) {
    const rows = ledger.rows.filter(row => row.kind === kind)
    out.push(`## ${kind}（${rows.length}）`, '')
    for (const row of rows) {
      out.push(`### ${row.subject} · ${row.verdict}`)
      out.push(`- 否定方式：${row.by}`)
      if (row.claim) out.push(`- 内容：${row.claim}`)
      if (row.detail) out.push(`- 说明：${row.detail.replace(/\n/g, ' ')}`)
      if (row.quote) out.push(`- 原文摘录：${row.quote.replace(/\n/g, ' ')}`)
      if (row.sourceUrl) out.push(`- 出处：${row.sourceUrl}${row.publishedAt ? `（${row.publishedAt}）` : ''}`)
      if (row.who) out.push(`- 涉及议员：${row.who}`)
      if (row.questionIds.length) out.push(`- 影响的题：${row.questionIds.join('、')}`)
      out.push(`- 人工核对：${row.mark ? row.mark.label + (row.mark.note ? `（${row.mark.note}）` : '') : '待核对'}`)
      out.push('')
    }
  }
  if (ledger.orphanMarks?.length) {
    out.push(`## 账本里已没有对应行的核对记录（${ledger.orphanMarks.length}）`, '')
    for (const mark of ledger.orphanMarks) {
      out.push(`- ${mark.key}：${mark.label}${mark.note ? `（${mark.note}）` : ''}${mark.snapshot?.claim ? `；当时内容：${mark.snapshot.claim}` : ''}`)
    }
    out.push('')
  }
  return out.join('\n')
}

/**
 * What a review starts from when a person restored rows of the ledger: each currently restored row becomes a line
 * of new information, with the person's reason, and the review reopens the questions those rows bore on. Only
 * questions a review can reopen are chosen; null when nothing is restored.
 */
export function reviewPrefill(ledger, optionIds) {
  const restored = (ledger?.rows || []).filter(row => row.mark?.status === 'RESTORED')
  if (!restored.length) return null
  const touched = new Set(restored.flatMap(row => row.questionIds))
  return {
    questionIds: optionIds.filter(id => touched.has(id)),
    facts: restored.map(row => `会后人工核对恢复（${row.subject}）：${row.claim}`
      + (row.mark.note ? `（理由：${row.mark.note}）` : '')),
    source: '会后人工核对',
    count: restored.length
  }
}
