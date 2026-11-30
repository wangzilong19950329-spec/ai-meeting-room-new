import { readFileSync } from 'node:fs'

export const EMPTY_MATERIALS = '这场会议没有记录复估时看到的材料'
export const FIRST_REPLY = '  想改变需求判断，但没有按格式作答。\n<script>原始文字</script> & "保留空白"  '
export const REWRITE_REPLY = '\n```json\n{"answers":[]}\n```\n'
export const INVALID_REASON = '重写后仍缺少有效答案'
export const REWRITE_REASON = '首份回复不是有效 JSON'

export const oldMeeting = id => JSON.parse(readFileSync(
  new URL(`../../../../scripts/fixtures/roundtable-v2-meeting-${id}.json`, import.meta.url), 'utf8'))

export function auditMeeting() {
  const members = [{ id: 21, memberName: '甲', modelType: 'test-model' },
    { id: 22, memberName: '乙', modelType: 'test-model' }]
  const answer = member => ({ memberId: member.id, memberName: member.memberName, skipped: false,
    answers: [{ questionId: 'Q1', optionId: 'A', reasons: [{ text: '公开资料支持改善', factIds: ['F-1'] }],
      falsifier: '若需求下降则判断失效' }] })
  return {
    meeting: { id: 601, status: 2, members },
    v2: {
      issueCard: { topic: '需求与盈利', subQuestions: [{ id: 'Q1', title: '需求',
        options: [{ id: 'A', label: '改善' }, { id: 'B', label: '下降' }] }] },
      facts: [{ id: 'F-1', tier: 'F', statement: '公开资料支持改善' }],
      answers: members.map(answer), finalAnswers: members.map(answer), secondFinalAnswers: members.map(answer),
      result: { loops: 2, conclusions: [], disputes: [], changes: [] }
    }
  }
}

// Same payload fields as the backend's reestimate-input endpoint, without the ApiResponse envelope.
export function savedInput(memberId = 21, round = 1) {
  return { recorded: true, memberId, memberName: memberId === 21 ? '甲' : '乙', round,
    system: `系统原文 ${memberId}/${round}\n只输出 JSON。`,
    prompt: `完整提示原文 ${memberId}/${round}\n  匿名分布与材料 <原文> & "逐字保留"\n`,
    summary: { factCount: 3, addedAfterAnswerIds: ['F-3'],
      crossExams: [{ questionId: 'Q1', title: '需求', question: '订单是否仍在增长？', reply: '增长已放缓。' }],
      redTeam: round === 1 ? { questionId: 'Q1', title: '需求', argument: '若需求转弱，共识可能失效。' } : null,
      userNotesIncluded: true } }
}

export function withRawReplies(record) {
  Object.assign(record, { reason: INVALID_REASON, rewriteReason: REWRITE_REASON,
    rawReplies: { first: FIRST_REPLY, rewrite: REWRITE_REPLY } })
  return record
}

// Freeze the legacy wording independently of the code under test.
export const LEGACY_FLAGS = {
  100: [
    '国内黄金ETF基金经理全程没有作答（模型调用失败），这场实际只有 2 人。',
    '宏观对冲基金经理在第 1 轮再估的 3 处改判，全部改成了技术派分析师上一轮的选项；两人会议里，匿名分布等于告诉了他对方选什么。是被说服还是跟随，要看他的改判理由。',
    '宏观对冲基金经理的第 2 轮再估作答无效，沿用上一轮答案；他这一轮原本的回复没有保存，看不到他想改什么。',
    '「避险与地缘政治风险环境」从分歧到一致，又回到分歧（盲答 → 第 1 轮再估 → 第 2 轮再估）。',
    '技术派分析师和宏观对冲基金经理在「避险与地缘政治风险环境」上互换了立场：最后的分歧和一开始方向相反。',
    'G-12 是一直没能核实的缺口（回原文也「原文没找到」），却被当作依据引用：技术·Q4。',
    'G-12 和 G-16 的原文里都是 146.21，核验却一个「原文没找到」、一个「原文一致」。哪边的结论靠的是哪一条，值得你看一眼。'
  ],
  99: [
    '股票技术趋势分析师在对照上一版把「未来三个月比亚迪自身月度销量与经销商库存相对2026年9月如何演变？」从「销量走弱且渠道库存上升」改成「销量基本平稳且渠道库存持平」，没写理由。',
    '股票行业轮动策略师在第 1 轮再估把结果题移动了 5 个百分点，没写理由。',
    'G-1 是一直没能核实的缺口（回原文也「原文没找到」），却被当作依据引用：深度·Q2、深度·结果题、技术·Q2、行业·Q2。',
    'G-2 是一直没能核实的缺口（回原文也「原文没找到」），却被当作依据引用：深度·结果题、行业·Q2、深度·Q2、技术·Q2。'
  ]
}
