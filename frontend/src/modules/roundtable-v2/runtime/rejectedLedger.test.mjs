import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRejectedLedger, ledgerToCsv, ledgerToMarkdown } from './rejectedLedger.mjs'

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
  Object.assign(l1, { originalStatement: l1.statement, statement: correction.statement, tier: 'F', sourceCheck: correction })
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
  assert.equal(entry.verdict, '原文更正')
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

test('both exports carry every row; the CSV quotes commas, quotes and line breaks', () => {
  const ledger = buildRejectedLedger(checked())
  ledger.rows[0].detail = '含逗号, 含"引号"\n和换行'
  const csv = ledgerToCsv(ledger)
  const lines = csv.split('\r\n').filter(Boolean)
  assert.equal(lines[0], '类型,对象,否定方式,结论,内容,说明,原文摘录,出处,涉及议员,影响的题')
  assert.ok(csv.includes('"含逗号, 含""引号""\n和换行"'))
  const markdown = ledgerToMarkdown(ledger, '宁德时代未来三个月走势')
  assert.match(markdown, /^# 被否定账本：宁德时代未来三个月走势/)
  for (const item of ledger.rows) assert.ok(markdown.includes(item.verdict))
  assert.equal((markdown.match(/^### /gm) || []).length, ledger.rows.length)
})
