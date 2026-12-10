// The blind-answer brief a member gets, ported line for line from the Java RoundtableV2Service: memberSystem, the
// crux form of cardAndFacts (card header, outcome question, fact sheet with its check labels) and cruxAnswerPrompt.
// Facts and cards are read the way fastjson reads them: a missing string prints as "null", blank means Java
// String.isBlank. The same card and facts give the same text as Java to the character (test/brief.test.mjs).
import { javaBlank } from './blind-parser.mjs';

/** Asks members to copy the markers; Java added it on 2026-12-07 (commit 1d22a03). */
export const COPY_MARKERS = '下面带【】的标题和“字段名：”是程序读取用的标记，请逐字照抄，不要改写，也不要用 Markdown 标题或加粗代替。';
export const BLIND_SYSTEM_SUFFIX = '你独立预测结果题，看不到其他议员的观点。请用分节中文作答。';

const VERIFIED = 'VERIFIED', CONTRADICTED = 'CONTRADICTED', NOT_FOUND = 'NOT_FOUND', UNAVAILABLE = 'UNAVAILABLE',
  PARTIAL = 'PARTIAL', EVENT_NOT_FOUND = 'EVENT_NOT_FOUND';

/** fastjson getString: null when absent, objects as JSON, everything else as text. */
const str = v => (v === null || v === undefined ? null : typeof v === 'string' ? v : typeof v === 'object' ? JSON.stringify(v) : String(v));
/** What StringBuilder.append prints for a getString result. */
const shown = v => str(v) ?? 'null';
const obj = v => (v && typeof v === 'object' && !Array.isArray(v) ? v : null);
const bool = v => v === true || v === 1 || v === 'true';
const blank = text => text === null || javaBlank(text);
const firstNonBlank = (first, second) => (blank(first) ? second : first);
const rejectedBySource = status => status === CONTRADICTED || status === EVENT_NOT_FOUND;

/** A checked fact says what the source check found; a low-confidence fact it could not settle keeps its tier. */
function factLabel(tier, checked) {
  if (checked === CONTRADICTED) return '原文不支持，不能作依据';
  if (checked === EVENT_NOT_FOUND) return '事件未找到，不能作依据';
  if (tier === 'F') return checked === VERIFIED ? '原文核实' : '已核实';
  if (tier === 'L') {
    return checked === PARTIAL ? '部分核实' : checked === NOT_FOUND ? '原文未找到' : checked === UNAVAILABLE ? '未能核对' : '低置信';
  }
  return '缺口';
}

/** The member's identity line (Java memberSystem). */
export function memberSystem(member) {
  const persona = str(member?.persona);
  return `你是「${shown(member?.name)}」，参加一场圆桌研判。你的分析视角：${firstNonBlank(persona, '独立分析')}\n`;
}

/** The card and the fact sheet, as Java's cardAndFacts(outcomeCard(card), facts, Set.of(), true) prints them. */
export function cardAndFacts(card, outcome, facts) {
  let sb = `【问题卡】\n议题：${shown(card.topic)}`;
  if (!blank(str(card.horizon))) sb += `；展望期：${str(card.horizon)}`;
  sb += `；截至：${shown(card.asOf)}\n结果题：\n`;
  sb += `${shown(outcome.id)} ${shown(outcome.title)}${outcome.kind === 'PROBABILITY' ? '（给每个区间打百分比，合计为 100%）' : ''}：`;
  sb += outcome.options.map(o => `${shown(o.id)} ${shown(o.label)}`).join(' / ') + '\n';
  sb += '\n【事实底稿】只能引用这里的事实；L 为低置信资料，G 为没能核实的缺口。\n';
  for (const fact of facts) {
    const tier = str(fact.tier);
    const check = obj(fact.sourceCheck);
    const checked = check ? str(check.status) : null;
    const disputed = bool(fact.disputed);
    let label = disputed ? '核对有争议，不能单独作依据' : factLabel(tier, checked);
    if (!disputed && !rejectedBySource(checked) && bool(fact.singleModel)) {
      label += '，只有一个模型核实，不能单独作依据';
    } else if (!disputed && !rejectedBySource(checked) && bool(fact.heldForReview)) {
      label += '，公司类数据验证期，不能单独作依据';
    }
    sb += `${shown(fact.id)} [${label}] `;
    const challenge = obj(fact.challengeCheck) ?? check;
    if (challenge && bool(challenge.userChallenge)) {
      const verdict = str(challenge.status);
      const verdictLabel = verdict === CONTRADICTED ? '与原文矛盾' : verdict === VERIFIED ? '原文支持'
        : verdict === UNAVAILABLE ? '未能核对' : verdict === EVENT_NOT_FOUND ? '原文未提及这件事' : '部分核实';
      sb += `【你质疑后原文复核：${verdictLabel}——${firstNonBlank(str(challenge.explanation), '见原文核对判定')}`
        + `；质疑理由：${shown(challenge.challengeReason)}】 `;
    }
    if (tier === 'G') {
      sb += `${shown(fact.question)}（未能核实）`;
    } else {
      sb += shown(fact.statement);
      if (!blank(str(fact.limitation))) sb += `（限制：${str(fact.limitation)}）`;
      if (tier === 'L' && checked === PARTIAL) {
        const missing = str(check.explanation);
        if (!blank(missing)) sb += `（部分核实：${missing}）`;
      }
      if (disputed) {
        sb += `（第一次核对：${shown(checked)}；议员异议后复核：${shown(check.appeal.recheck.status)}）`;
      } else if (rejectedBySource(checked)) {
        const why = str(check.explanation);
        sb += `（原文核对：${blank(why) ? '原文不支持这个说法' : why}`
          + `${checked === EVENT_NOT_FOUND ? '；原文说的另一件事见 ' : '；原文的说法见 '}${shown(fact.id)}R）`;
      }
    }
    sb += '\n';
  }
  return sb;
}

/** The blind-answer prompt (Java cruxAnswerPrompt): card and facts, then how to answer. */
export function blindPrompt(card, outcome, facts) {
  return cardAndFacts(card, outcome, facts)
    + '\n【作答要求】用分节中文独立表达判断，不使用 JSON。先给结果题五档百分比，每档在 0–100% 之间，合计 100%（允许舍入误差 ±1）。'
    + COPY_MARKERS + '\n【结果题】' + outcome.options.map(o => `${shown(o.label)}：x%　`).join('')
    + '\n理由：说明概率判断并引用可见的事实编号。\n'
    + '然后给 3–5 个驱动，编号从 1 连续递增，每个都用以下格式，所有字段必须填写：\n'
    + '【驱动 N】主张\n依据：引用上面可见的事实编号（F-、L-、G-），说明证据及限制。\n'
    + '我的预测：可核验的未来预测，明确范围和期限；预测数字要明确为假设，不冒充已知事实。\n'
    + '什么情况说明我错了：可以推翻判断的具体信号。\n对结果题的影响：说明哪些区间概率会改变以及方向。\n'
    + '重要性：1–5 的整数\n低置信资料和缺口应保留其限制，不要杜撰事实编号。';
}

/** {system, prompt} of one member's blind answer, as Java's cruxAnswer sends them. */
export function blindBrief({ card, outcome, facts, member }) {
  return { system: memberSystem(member) + BLIND_SYSTEM_SUFFIX, prompt: blindPrompt(card, outcome, facts) };
}
