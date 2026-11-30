import { readFileSync } from 'node:fs'

// Same intervention payload as RoundtableV2ChallengeIntegrationTest; boundaries use live-view phases.
export const challengeReason = '这里把框架协议当成了已签订单，请回原文核对'
export const quotedReason = '已签订单足以支撑需求走强'
export const memberReply = '修正：框架协议不能代表已签订单，依据 F-1 保留谨慎判断。'
export const factVerdict = {
  factId: 'L-1', status: 'CONTRADICTED', explanation: '框架协议不是已签订单',
  statement: '框架协议60亿元，尚未签约', quote: '框架协议60亿元，尚未签约',
  sourceUrl: 'https://example.org/original', publishedAt: '2026-10-01',
  userChallenge: true, challengeReason
}

export function challenge(type, status = 'QUEUED') {
  return {
    kind: `HUMAN_${type.toLowerCase()}`, type, content: challengeReason, status,
    createdAt: '2026-10-01T01:00:00Z',
    ...(type === 'CHALLENGE_FACT' ? { factId: 'L-1' } : {
      targetMemberId: 21, targetName: '甲', target: { stage: 'blind', questionId: 'Q1', quote: quotedReason }
    }),
    submittedAtBoundary: { phase: 'blind', memberId: 21, memberName: '甲', label: '甲背靠背作答之后' },
    ...(status === 'APPLIED' ? {
      appliedAt: '2026-10-01T01:01:00Z',
      appliedAtBoundary: { phase: 'blind', memberId: 23, memberName: '丙', label: '丙背靠背作答之后', answeredMemberIds: [21, 22, 23] },
      ...(type === 'CHALLENGE_FACT' ? { sourceCheck: structuredClone(factVerdict) } : { reply: memberReply })
    } : {})
  }
}

export function challengeMeeting() {
  const members = ['甲', '乙', '丙'].map((memberName, i) => ({ id: 21 + i, memberName, modelType: 'test-model' }))
  const answers = members.map(m => ({ memberId: m.id, memberName: m.memberName, answers: [{
    questionId: 'Q1', optionId: 'A', reasons: [{ text: quotedReason, factIds: ['L-1'] }], falsifier: '若需求转弱则判断失效'
  }] }))
  const exam = { questionId: 'Q1', title: '需求', a: { memberId: 21, memberName: '甲', optionId: 'A' },
    b: { memberId: 22, memberName: '乙', optionId: 'B' }, question: '为什么认为需求偏弱？',
    reply: '【反驳】框架协议不能当成已签订单。', stance: '反驳' }
  return {
    meeting: { status: 1, title: '订单与需求', members },
    v2: {
      issueCard: { topic: '订单与需求', asOf: '2026-10-01', subQuestions: [{
        id: 'Q1', title: '需求', options: [{ id: 'A', label: '偏强' }, { id: 'B', label: '偏弱' }]
      }] },
      facts: [{ id: 'F-1', tier: 'F', question: '营收', statement: '营收100亿元', source: 'https://example.org/revenue' },
        { id: 'L-1', tier: 'L', question: '订单', statement: '已签订单80亿元', source: 'https://example.org/orders' }],
      answers, informedAnswers: structuredClone(answers), finalAnswers: structuredClone(answers),
      secondFinalAnswers: structuredClone(answers), crossExams: [exam], secondCrossExams: [structuredClone(exam)],
      redTeam: { memberId: 23, memberName: '丙', title: '需求', optionLabel: '偏强', argument: '需求转弱会推翻结论' },
      interventions: []
    }
  }
}

const compiledComponents = new Map()
export async function loadComponent(name) {
  return compileComponent(new URL(`../../../components/${name}.vue`, import.meta.url))
}

// Compile the real component, resolving imports only; no source rewriting or private state injection.
async function compileComponent(url) {
  if (compiledComponents.has(url.href)) return compiledComponents.get(url.href)
  const { parse, compileScript } = await import('@vue/compiler-sfc')
  const { descriptor } = parse(readFileSync(url, 'utf8'), { filename: url.pathname })
  let code = compileScript(descriptor, { id: url.pathname, inlineTemplate: true }).content
  for (const match of [...code.matchAll(/from (['"])([^'"]+)\1/g)]) {
    const specifier = match[2]
    const resolved = specifier.startsWith('@/') ? new URL(`../../../${specifier.slice(2)}`, import.meta.url)
      : specifier.startsWith('.') ? new URL(specifier, url) : new URL(import.meta.resolve(specifier))
    const target = resolved.pathname.endsWith('.vue') ? await compileComponent(resolved) : resolved.href
    code = code.replace(match[0], `from ${JSON.stringify(target)}`)
  }
  const moduleUrl = `data:text/javascript;base64,${Buffer.from(code).toString('base64')}`
  compiledComponents.set(url.href, moduleUrl)
  return moduleUrl
}

export async function renderComponent(name, props) {
  const { createSSRApp } = await import('vue')
  const { createRouter, createMemoryHistory } = await import('vue-router')
  const { renderToString } = await import('@vue/server-renderer')
  const { default: ElementPlus, ID_INJECTION_KEY } = await import('element-plus')
  const { default: Component } = await import(await loadComponent(name))
  const app = createSSRApp(Component, props)
  app.use(ElementPlus)
  app.use(createRouter({ history: createMemoryHistory(), routes: [] }))
  app.provide(ID_INJECTION_KEY, { prefix: 100, current: 0 })
  return renderToString(app)
}
