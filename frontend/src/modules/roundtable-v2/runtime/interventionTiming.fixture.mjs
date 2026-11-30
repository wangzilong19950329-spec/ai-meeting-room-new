// Public intervention contract shared with RoundtableV2FlowIntegrationTest.
// phase uses live-view keys; round/question are one-based within the named member's round.
export function appliedIntervention(type, boundary = {}) {
  return {
    kind: `HUMAN_${type.toLowerCase()}`,
    type,
    content: type === 'FACT' ? '供应商确认新增产能已经投产' : '供应商新增产能是否已经投产？',
    status: 'APPLIED',
    factIds: [type === 'FACT' ? 'F-90' : 'F-91'],
    appliedAtBoundary: {
      phase: 'research', memberId: 21, memberName: '宏观策略分析师', round: 2, question: 2,
      label: '宏观策略分析师第 2 轮第 2 题之后', answeredMemberIds: [], ...boundary
    }
  }
}

export function interventionMeeting() {
  const members = [
    { id: 21, memberName: '宏观策略分析师', modelType: 'model-a' },
    { id: 22, memberName: '产业分析师', modelType: 'model-b' }
  ]
  return {
    meeting: { status: 1, members },
    v2: {
      issueCard: { topic: '新增产能影响', subQuestions: [
        { id: 'Q1', title: '产能', options: [{ id: 'A', label: '支撑' }, { id: 'B', label: '拖累' }] }
      ] },
      facts: [{ id: 'F-1', tier: 'F', question: '共享底稿问题', statement: '已公开的原始产能' }],
      research: members.map((member, i) => ({ memberId: member.id, memberName: member.memberName, rounds: [
        { round: 1, questions: [{ question: '首轮问题', searched: [`F-${i * 10 + 2}`] }] },
        { round: 2, questions: [
          { question: '本轮第一题', reused: ['F-1'] },
          { question: '刚完成的问题', searched: [`F-${i * 10 + 3}`] },
          { question: '下一道问题', searched: [`F-${i * 10 + 4}`] }
        ] }
      ] })),
      answers: members.map(member => ({ memberId: member.id, memberName: member.memberName,
        answers: [{ questionId: 'Q1', optionId: 'A', reasons: [] }] })),
      interventions: []
    }
  }
}
