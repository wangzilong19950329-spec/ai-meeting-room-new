import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRejectedLedger, ledgerToCsv, ledgerToMarkdown, reviewPrefill } from './rejectedLedger.mjs'

const sample = JSON.parse(readFileSync(
  new URL('../../../../scripts/fixtures/roundtable-v2-sample.json', import.meta.url), 'utf8'))

const clone = (value) => JSON.parse(JSON.stringify(value))

// The sample after a source check: L-1 was corrected by the original, G-1 could not be found in it.
function checked() {
  const v2 = clone(sample)
  const l1 = v2.facts.find(fact => fact.id === 'L-1')
  const correction = {
    factId: 'L-1', status: 'CONTRADICTED', statement: '订单规模800亿元', quote: '订单总额约人民币800亿元',
    sourceUrl: 'https://example.org/filing.pdf', publishedAt: '2026-10-10', explanation: '原文是800亿元，不是80亿'
  }
  // The rejected claim stays as it was; what the source says is a fact of its own.
  l1.sourceCheck = correction
  v2.facts.push({
    id: 'L-1R', tier: 'F', question: l1.question, statement: correction.statement, source: correction.sourceUrl, corrects: 'L-1',
    sourceCheck: { ...correction, factId: 'L-1R', status: 'VERIFIED' }
  })
  const notFound = { factId: 'G-1', status: 'NOT_FOUND', reason: 'NOT_ADDRESSED', explanation: '原文没有谈关税' }
  v2.facts.find(fact => fact.id === 'G-1').sourceCheck = notFound
  v2.sourceCheck = { targets: ['L-1', 'G-1'], checks: [correction, notFound], done: true }
  v2.interventions = [
    { type: 'FACT', content: '公司已公告回购', status: 'EXPIRED', note: '会议已收尾，未及处理' },
    { type: 'SEARCH', content: '查最新出货量', status: 'APPLIED', factIds: ['F-21'] }
  ]
  return v2
}

const row = (ledger, key) => ledger.rows.find(item => item.key === key)

test('nothing to list until the moderator has written the issue card', () => {
  assert.equal(buildRejectedLedger(null), null)
  assert.equal(buildRejectedLedger({ issueCard: null }), null)
})

test('a fact the original corrected is one evidence row with the old claim, the original and the questions citing it', () => {
  const entry = row(buildRejectedLedger(checked()), 'fact:L-1')
  assert.equal(entry.kind, '证据')
  assert.equal(entry.verdict, '原文不支持')
  assert.equal(entry.claim, '待核验的订单规模80亿')
  assert.match(entry.detail, /原文是800亿元/)
  assert.equal(entry.quote, '订单总额约人民币800亿元')
  assert.equal(entry.sourceUrl, 'https://example.org/filing.pdf')
  assert.deepEqual(entry.questionIds, ['Q2'])
})

test('a gap the search could not verify and the source check could not find stays one row with both steps', () => {
  const entry = row(buildRejectedLedger(checked()), 'fact:G-1')
  assert.equal(entry.kind, '证据')
  assert.equal(entry.claim, '海外关税影响多大？')
  assert.deepEqual(entry.steps.map(step => [step.by, step.verdict]), [
    ['审核搜索', '审核搜索未能核实'],
    ['原文核对', '原文未找到']
  ])
  assert.equal(entry.verdict, '原文未找到')
})

test('facts the check confirmed, or never touched, are not in the ledger', () => {
  const v2 = checked()
  v2.sourceCheck.checks.push({ factId: 'F-4', status: 'VERIFIED', statement: 'x' })
  const keys = buildRejectedLedger(v2).rows.map(item => item.key)
  assert.ok(!keys.includes('fact:F-4'))
  assert.ok(!keys.includes('fact:F-1'))
})

test('a member who switched answers leaves the abandoned choice and its reasons as an argument row', () => {
  const entry = row(buildRejectedLedger(clone(sample)), 'choice:丙:Q2:A')
  assert.equal(entry.kind, '论点')
  assert.equal(entry.by, '议员改选')
  assert.equal(entry.verdict, '放弃原选择')
  assert.equal(entry.who, '丙')
  assert.match(entry.claim, /订单与需求.*偏强/)
  assert.match(entry.detail, /改为「偏弱」.*质询后认为订单增速放缓的证据更扎实/)
  assert.deepEqual(entry.questionIds, ['Q2'])
})

test('a challenge the other side withstood is a rejected argument of the asker', () => {
  const entry = row(buildRejectedLedger(clone(sample)), 'exam:1:Q2:甲>乙')
  assert.equal(entry.kind, '论点')
  assert.equal(entry.by, '质询')
  assert.equal(entry.verdict, '质询未被接受')
  assert.equal(entry.who, '甲')
  assert.equal(entry.claim, '甲：请说明你的判断依据哪条事实。')
  assert.match(entry.detail, /乙.*维持「偏弱」/)
})

test('a challenge the program dropped is listed so a person can see what never reached the other side', () => {
  const v2 = clone(sample)
  Object.assign(v2.crossExams[0], { failed: true, reason: '质询内容含有资料里找不到来源的数字，重写后仍不合格', question: null, reply: null })
  const entry = row(buildRejectedLedger(v2), 'exam:1:Q2:甲>乙')
  assert.equal(entry.by, '程序')
  assert.equal(entry.verdict, '质询被作废')
  assert.match(entry.detail, /找不到来源的数字/)
})

test('a red-team argument nobody acted on is a rejected argument', () => {
  const entry = row(buildRejectedLedger(clone(sample)), 'redteam:Q1')
  assert.equal(entry.kind, '论点')
  assert.equal(entry.by, '红队')
  assert.equal(entry.verdict, '红队论证未被采纳')
  assert.equal(entry.who, '丙')
  assert.match(entry.claim, /需求转弱/)
})

test('your interventions the meeting never handled are listed; handled ones are not', () => {
  const ledger = buildRejectedLedger(checked())
  const expired = ledger.rows.filter(item => item.by === '你的介入')
  assert.equal(expired.length, 1)
  assert.equal(expired[0].kind, '证据')
  assert.equal(expired[0].claim, '公司已公告回购')
  assert.equal(expired[0].verdict, '会议结束未处理')
})

test('counts split evidence and arguments', () => {
  const ledger = buildRejectedLedger(checked())
  assert.equal(ledger.counts.evidence, ledger.rows.filter(item => item.kind === '证据').length)
  assert.equal(ledger.counts.argument, ledger.rows.filter(item => item.kind === '论点').length)
  assert.equal(ledger.counts.evidence + ledger.counts.argument, ledger.rows.length)
})

test('the latest mark on a row shows with its note and earlier marks stay as its history', () => {
  const v2 = clone(sample)
  v2.ledgerMarks = [
    { key: 'redteam:Q1', status: 'RESTORED', note: '这条其实有道理', markedAt: '2026-10-25T01:00:00Z' },
    { key: 'redteam:Q1', status: 'CONFIRMED', note: '复查后仍不采纳', markedAt: '2026-10-25T02:00:00Z' }
  ]
  const ledger = buildRejectedLedger(v2)
  const entry = row(ledger, 'redteam:Q1')
  assert.deepEqual(entry.mark, { status: 'CONFIRMED', label: '已确认否定', note: '复查后仍不采纳', markedAt: '2026-10-25T02:00:00Z' })
  assert.deepEqual(entry.markHistory.map(mark => mark.label), ['已恢复', '已确认否定'])
  assert.equal(row(ledger, 'choice:丙:Q2:A').mark, null)
  assert.deepEqual(ledger.counts.marks, { confirmed: 1, restored: 0, unmarked: ledger.rows.length - 1 })
})

test('a mark for a row the ledger no longer has is still shown, not dropped', () => {
  const v2 = clone(sample)
  v2.ledgerMarks = [{
    key: 'fact:G-9', status: 'RESTORED', note: '应当恢复', markedAt: '2026-10-25T01:00:00Z',
    snapshot: { kind: '证据', subject: 'G-9', by: '审核搜索', verdict: '审核搜索未能核实', claim: '某个缺口' }
  }]
  const ledger = buildRejectedLedger(v2)
  assert.deepEqual(ledger.orphanMarks.map(mark => [mark.key, mark.label, mark.snapshot.claim]), [['fact:G-9', '已恢复', '某个缺口']])
})

test('both exports carry every row; the CSV quotes commas, quotes and line breaks', () => {
  const v2 = checked()
  v2.ledgerMarks = [{ key: 'fact:L-1', status: 'RESTORED', note: '800亿才对，应恢复', markedAt: '2026-10-25T01:00:00Z' }]
  const ledger = buildRejectedLedger(v2)
  ledger.rows[0].detail = '含逗号, 含"引号"\n和换行'
  const csv = ledgerToCsv(ledger)
  const lines = csv.split('\r\n').filter(Boolean)
  assert.equal(lines[0], '类型,对象,否定方式,结论,内容,说明,原文摘录,出处,涉及议员,影响的题,人工核对,核对备注')
  assert.ok(lines.some(line => line.endsWith(',已恢复,800亿才对，应恢复')))
  assert.ok(lines.some(line => line.endsWith(',待核对,')))
  assert.match(ledgerToMarkdown(ledger, 't'), /- 人工核对：已恢复（800亿才对，应恢复）/)
  assert.ok(csv.includes('"含逗号, 含""引号""\n和换行"'))
  const markdown = ledgerToMarkdown(ledger, '宁德时代未来三个月走势')
  assert.match(markdown, /^# 被否定账本：宁德时代未来三个月走势/)
  for (const item of ledger.rows) assert.ok(markdown.includes(item.verdict))
  assert.equal((markdown.match(/^### /gm) || []).length, ledger.rows.length)
})

test('restored rows prefill a review: each becomes a line of new information and their questions are chosen', () => {
  const v2 = checked()
  v2.ledgerMarks = [
    { key: 'fact:L-1', status: 'RESTORED', note: '原文其实是80亿', markedAt: '2026-10-25T01:00:00Z' },
    { key: 'redteam:Q1', status: 'RESTORED', note: '', markedAt: '2026-10-25T01:01:00Z' },
    { key: 'fact:G-1', status: 'RESTORED', note: '', markedAt: '2026-10-25T01:02:00Z' },
    { key: 'fact:G-1', status: 'CONFIRMED', note: '复查后确实查不到', markedAt: '2026-10-25T01:03:00Z' }
  ]
  const prefill = reviewPrefill(buildRejectedLedger(v2), ['Q1', 'Q2'])
  assert.deepEqual(prefill.questionIds, ['Q1', 'Q2'])
  assert.deepEqual(prefill.facts, [
    '会后人工核对恢复（L-1）：待核验的订单规模80亿（理由：原文其实是80亿）',
    '会后人工核对恢复（红队 · Q1）：若下一季度需求转弱，这条结论最可能失效。'
  ])
  assert.equal(prefill.source, '会后人工核对')
  assert.equal(prefill.count, 2)
})

test('nothing to prefill when no row is currently restored; questions outside the review options are left out', () => {
  assert.equal(reviewPrefill(buildRejectedLedger(clone(sample)), ['Q1', 'Q2']), null)
  const v2 = checked()
  v2.ledgerMarks = [{ key: 'fact:G-1', status: 'RESTORED', note: '', markedAt: '2026-10-25T01:00:00Z' }]
  v2.answers[0].answers.find(item => item.questionId === 'OUTCOME').reasons[0].factIds.push('G-1')
  assert.deepEqual(reviewPrefill(buildRejectedLedger(v2), ['Q1', 'Q2']).questionIds, [])
})

test('a claim whose event the source does not hold is a rejected evidence row; the source version beside it is not', () => {
  const v2 = clone(sample)
  const check = { factId: 'L-1', status: 'EVENT_NOT_FOUND', reason: 'SOURCE_PREDATES_EVENT', explanation: '原文发布于 2024-02-07，早于说法里的 2026-10-09', publishedAt: '2024-02-07' }
  v2.facts.find(fact => fact.id === 'L-1').sourceCheck = check
  v2.facts.push({ id: 'L-1R', tier: 'F', statement: '另一件事', corrects: 'L-1', sourceCheck: { factId: 'L-1R', status: 'VERIFIED' } })
  v2.sourceCheck = { targets: ['L-1'], done: true, checks: [check] }
  const ledger = buildRejectedLedger(v2)
  assert.equal(row(ledger, 'fact:L-1').verdict, '事件未找到')
  assert.equal(row(ledger, 'fact:L-1R'), undefined)
})

test('a doubt about a program-computed statistic that was not sent to the source is listed, not dropped', () => {
  const v2 = clone(sample)
  v2.sourceCheck = { targets: [], done: true, checks: [], notChecked: [
    { factId: 'F-2', trigger: '丙质疑：回撤口径可疑', why: '程序根据行情数据计算的统计，没有原文可核对' }
  ] }
  const entry = row(buildRejectedLedger(v2), 'challenge:F-2')
  assert.equal(entry.kind, '论点')
  assert.equal(entry.by, '程序')
  assert.equal(entry.verdict, '质疑未送核对')
  assert.equal(entry.claim, '丙质疑：回撤口径可疑')
  assert.equal(entry.detail, '程序根据行情数据计算的统计，没有原文可核对')
  assert.equal(entry.who, '丙')
})

test('a fact members rebutted in their reasons is one evidence row naming each member', () => {
  const v2 = clone(sample)
  v2.finalAnswers[0].answers.find(a => a.questionId === 'Q2').reasons.push({ text: 'L-1 来源单一，不采信', factIds: ['L-1'], use: '反驳' })
  v2.finalAnswers[1].answers.find(a => a.questionId === 'Q2').reasons.push({ text: '订单数据未经核实', factIds: ['L-1'], use: '反驳' })
  v2.answers[0].answers.find(a => a.questionId === 'Q2').reasons.push({ text: 'L-1 来源单一，不采信', factIds: ['L-1'], use: '反驳' })
  const entry = row(buildRejectedLedger(v2), 'fact:L-1')
  assert.equal(entry.kind, '证据')
  assert.equal(entry.by, '议员反驳')
  assert.equal(entry.verdict, '议员不采信')
  assert.equal(entry.who, '甲、乙')
  assert.equal(entry.steps.length, 2, 'the same reason repeated across rounds counts once')
  assert.deepEqual(entry.questionIds, ['Q2'])
})

test('a response that accepted the challenge but kept its choice sets the responder argument aside', () => {
  const v2 = clone(sample)
  Object.assign(v2.crossExams[0], { stance: '接受', reply: '乙：承认依据不足。' })
  const entry = row(buildRejectedLedger(v2), 'exam:1:Q2:甲>乙')
  assert.equal(entry.by, '质询')
  assert.equal(entry.verdict, '被质询者接受')
  assert.equal(entry.who, '乙')
  assert.match(entry.claim, /订单规模80亿元/)
  assert.match(entry.detail, /甲质询：甲：请说明你的判断依据哪条事实。；乙回应：乙：承认依据不足。/)
})

test('a disputed fact, an appeal the recheck did not support and one it could not settle are all in the ledger', () => {
  const v2 = clone(sample)
  const appeal = (by, outcome, status) => ({ by: [by], reasons: [`${by}（页面不对）：说的是另一份订单`], outcome, recheck: { status } })
  v2.facts.find(f => f.id === 'L-1').disputed = true
  v2.sourceCheck = { targets: ['L-1', 'F-4', 'G-1'], done: true, appealsDone: true, checks: [
    { factId: 'L-1', status: 'CONTRADICTED', disputed: true, appeal: appeal('甲', 'DISPUTED', 'VERIFIED') },
    { factId: 'F-4', status: 'VERIFIED', appeal: appeal('乙', 'UPHELD', 'VERIFIED') },
    { factId: 'G-1', status: 'NOT_FOUND', appeal: appeal('丙', 'UNRESOLVED', 'UNAVAILABLE') }
  ] }
  const ledger = buildRejectedLedger(v2)
  const disputed = row(ledger, 'fact:L-1')
  assert.equal(disputed.by, '异议复核')
  assert.equal(disputed.verdict, '核对有争议')
  assert.equal(disputed.steps[0].verdict, '原文不支持', 'the first verdict stays in the history')
  const upheld = row(ledger, 'appeal:F-4')
  assert.equal(upheld.kind, '论点')
  assert.equal(upheld.verdict, '异议未成立')
  assert.equal(upheld.who, '乙')
  assert.match(upheld.claim, /说的是另一份订单/)
  assert.equal(row(ledger, 'appeal:G-1').verdict, '异议未能复核')
})
