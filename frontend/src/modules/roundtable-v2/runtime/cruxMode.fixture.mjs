import { readFileSync } from 'node:fs'

const read = name => JSON.parse(readFileSync(new URL(`../../../../../src/test/resources/${name}`, import.meta.url), 'utf8'))
export const blockedReason = 'CRUX 模式需要可按价格序列判定的结果题 OUTCOME，请确认议题和价格资料后继续'
export const pendingQuestion = '实际利率路径是否有可核实的最新观测？'
export const gateReason = '问题卡待确认，确认后开始取证'

// A compact reconstruction of the reported state, not a live export of meeting 108.
export function pausedModeFixture() {
  const source = read('crux-slice3b/paused-research.json')
  const record = kind => source.records.find(r => r.kind === kind).payload
  return { meeting: source.meeting, calls: [], v2: {
    discussionMode: record('MEETING_MODE').discussionMode,
    issueCard: record('ISSUE_CARD'), cardGate: record('CARD_GATE'), facts: record('FACT_BASE'),
    answers: [], research: [], peerReviews: [], peerResponses: [], peerReplies: [], peerReestimates: [],
    critiqueLedger: [], targetClasses: [], cruxes: [], sourceChecks: [], redTeam: source.pendingRedTeam
  } }
}
export function beforeCardFixture() {
  const f = pausedModeFixture()
  f.meeting.status = 0
  f.meeting.statusName = '未开始'
  f.meeting.workflow = { templateKey: 'roundtable-v2' }
  delete f.v2.issueCard
  delete f.v2.cardGate
  f.v2.facts = []
  return f
}
export function pendingGateFixture() {
  const f = pausedModeFixture()
  f.meeting.workflow.blockedReason = gateReason
  f.v2.cardGate = { enabled: true, pending: true }
  f.v2.facts = []
  return f
}
export function researchModeFixture() {
  const f = pausedModeFixture()
  f.meeting.status = 1
  f.meeting.statusName = '进行中'
  f.meeting.workflow = { templateKey: 'roundtable-v2', runStatus: 'RUNNING' }
  f.v2.outcomeQuestion = read('crux-slice1/outcome.json')
  f.v2.facts = [{ id: 'F-1', tier: 'F', statement: '现货黄金收盘3606.57美元/盎司。' }]
  f.v2.research = [{ memberId: 411, memberName: '宏观策略分析师', inProgress: true, facts: [], visibleFactIds: ['F-1'],
    rounds: [{ round: 1, questions: [{ question: '起点价格是什么？', reused: ['F-1'] }], pending: [pendingQuestion] }] }]
  return f
}
