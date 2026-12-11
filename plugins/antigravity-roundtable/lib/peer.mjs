// Review → response → reviewer reply, by the Java rules (CruxPeerDiscussion, CruxPeerParser), for the plugin's single
// review target (the outcome question): only a review that finds a problem goes to the author; an author who insists
// or partly concedes (and must name what is kept) gets one reply from the reviewer; each author's answer ends in one
// class. Shared by the server (stages, validation, briefs, report) and the pane.
import { MEMBERS, REVIEWS } from './meeting-config.mjs';

export const STANCES = ['承认', '部分承认', '坚持'];
export const REPLIES = ['撤回', '仍坚持'];
export const DISPUTES = ['事实口径', '推理', '预测'];
/** Author stances that go back to the reviewer (Java REPLY_STANCES since the user's 2026-12-05 request). */
export const REPLY_STANCES = ['坚持', '部分承认'];
const FACT_RULE = '仅使用下方可见底稿。F为已核实陈述；L是线索，未交叉核实；G只有问题，是缺口，不代表已有答案。不要联网或调用工具。\n';

export const reviewVerdict = text => (String(text ?? '').match(/结论：\s*(没问题|有问题)/) || [])[1] ?? null;

/** The block that starts with 【title】: the rest of that line, and the lines after it up to the next 【…】 heading. */
function block(text, title) {
  const lines = String(text ?? '').replace(/\r\n?/g, '\n').split('\n');
  const at = lines.findIndex(l => l.trim().startsWith(`【${title}】`));
  if (at < 0) return null;
  const end = lines.findIndex((l, i) => i > at && /^\s*【[^】]+】/.test(l));
  return { first: lines[at].trim().slice(title.length + 2).trim(), body: lines.slice(at + 1, end < 0 ? undefined : end) };
}

/** Named fields ("名：内容") of a block body; a field runs until the next named field. */
function fieldsOf(body, names) {
  const out = {}; let current = null;
  const start = new RegExp(`^[ \\t]*(${names.join('|')})[：:][ \\t]*(.*)$`);
  for (const line of body) {
    const m = line.match(start);
    if (m) { current = m[1]; out[current] = m[2]; } else if (current) out[current] += '\n' + line;
  }
  for (const k of Object.keys(out)) { out[k] = out[k].trim(); if (!out[k]) delete out[k]; }
  return out;
}

/** An author's response to a review that found a problem: {stance, reason, kept, error}. */
export function parseResponse(text) {
  const b = block(text, '回应 1');
  if (!b) return { stance: null, reason: null, kept: null, error: '缺少【回应 1】：第一行写承认、部分承认或坚持' };
  const errors = [];
  if (!STANCES.includes(b.first)) errors.push(`【回应 1】的“${b.first}”不合格，只能为承认、部分承认或坚持`);
  const f = fieldsOf(b.body, ['理由', '保留']);
  if (!f.理由) errors.push('缺少“理由：”');
  if (b.first === '部分承认' && !f.保留) errors.push('部分承认须用“保留：”写明保留的具体内容');
  return { stance: STANCES.includes(b.first) ? b.first : null, reason: f.理由 ?? null, kept: f.保留 ?? null, error: errors.length ? errors.join('；') : null };
}

/** Java CruxPeerParser.resolvingData: a data name, a publisher and a valid date to settle the forecast on. */
function resolvingDataErrors(data) {
  const errors = [];
  const publisher = data.match(/发布方[：:]\s*([^；;。\r\n]+)/);
  if (!publisher) errors.push('判定数据缺少发布方');
  else if (!data.slice(0, publisher.index).replace(/[；;\s　]/g, '')) errors.push('判定数据缺少数据名称');
  const date = data.match(/可判定日期[：:]\s*(\d{4})[-年/](\d{1,2})[-月/](\d{1,2})日?/);
  if (!date) errors.push('判定数据缺少可判定日期');
  else {
    const [y, m, d] = date.slice(1).map(Number), day = new Date(Date.UTC(y, m - 1, d));
    if (day.getUTCFullYear() !== y || day.getUTCMonth() !== m - 1 || day.getUTCDate() !== d) errors.push('判定数据的可判定日期无效');
  }
  return errors;
}

/** The reviewer's reply to an author who insisted or partly conceded. */
export function parseReply(text) {
  const empty = { reply: null, reason: null, disputeType: null, observable: null, prediction: null, resolvingData: null };
  const b = block(text, '答复 1');
  if (!b) return { ...empty, error: '缺少【答复 1】：第一行写撤回或仍坚持' };
  const errors = [];
  if (!REPLIES.includes(b.first)) errors.push(`【答复 1】的“${b.first}”不合格，只能为撤回或仍坚持`);
  const f = fieldsOf(b.body, ['理由', '分歧类型', '可观察量', '我的预测', '判定数据']);
  if (!f.理由) errors.push('缺少“理由：”');
  const insist = b.first === '仍坚持', forecast = insist && f.分歧类型 === '预测';
  if (insist && !DISPUTES.includes(f.分歧类型 ?? '')) errors.push('分歧类型只能为事实口径、推理或预测');
  if (forecast) {
    for (const name of ['可观察量', '我的预测', '判定数据']) if (!f[name]) errors.push(`缺少“${name}：”`);
    if (f.判定数据) errors.push(...resolvingDataErrors(f.判定数据));
  }
  return {
    reply: REPLIES.includes(b.first) ? b.first : null, reason: f.理由 ?? null,
    disputeType: insist ? f.分歧类型 ?? null : null,
    observable: forecast ? f.可观察量 ?? null : null, prediction: forecast ? f.我的预测 ?? null : null,
    resolvingData: forecast ? f.判定数据 ?? null : null,
    error: errors.length ? errors.join('；') : null,
  };
}

const reviewerOf = (author, reviews) => Object.keys(reviews).find(r => reviews[r] === author);

/** The members who act in a stage, in seat order, given what has been accepted so far. */
export function participants(accepted, stage, reviews = REVIEWS, members = MEMBERS) {
  if (stage === 'response') return members.filter(a => reviewVerdict(accepted[`review:${reviewerOf(a, reviews)}`]) === '有问题');
  if (stage === 'reply') return members.filter(r => reviewVerdict(accepted[`review:${r}`]) === '有问题'
    && REPLY_STANCES.includes(parseResponse(accepted[`response:${reviews[r]}`]).stance));
  return [...members];
}

/** An author's class after review (Java CruxPeerDiscussion.project for the outcome target). */
export function classify(accepted, author, reviews = REVIEWS) {
  const reviewer = reviewerOf(author, reviews);
  const verdict = reviewVerdict(accepted[`review:${reviewer}`]);
  if (!verdict) return '未审';
  if (verdict === '没问题') return '经审查成立';
  const response = accepted[`response:${author}`];
  if (!response) return '未回应';
  const stance = parseResponse(response).stance;
  const reply = accepted[`reply:${reviewer}`] ? parseReply(accepted[`reply:${reviewer}`]).reply : null;
  if (reply === '撤回') return stance === '部分承认' ? '经审查修正' : '经审查成立';
  if (stance === '坚持' || (stance === '部分承认' && reply === '仍坚持')) return '最终分歧';
  return '经审查修正';
}

/** The fact section of a member's blind brief (【事实底稿】 up to 【作答要求】). */
export function factsSection(prompt) {
  const from = prompt.indexOf('【事实底稿】'), to = prompt.indexOf('【作答要求】');
  return from < 0 ? '' : prompt.slice(from, to < 0 ? undefined : to).trim();
}

/** Java responsePrompt with the plugin's one opinion (the outcome question). */
export function responseBrief({ blind, review, facts }) {
  return '以下是你先前的完整答案及同事意见，请逐条判断。\n' + FACT_RULE
    + '每条意见恰好回应一次，选择“承认”“部分承认”或“坚持”，理由必须引用完整事实编号。部分承认须用“保留：”明确保留的具体内容，并在理由中说明接受什么。不要求同意意见，不重写整份答案。\n'
    + '只输出分段中文，不输出JSON或代码围栏。格式如下，覆盖1至1：\n【回应 1】承认／部分承认／坚持\n理由：……（引用事实编号）\n保留：（仅部分承认时必填，明确保留什么）\n\n'
    + '你先前的完整答案：\n' + blind + '\n\n' + facts + '\n\n同事意见：\n同事意见 1（结果题）\n' + review + '\n';
}

/** Java replyPrompt (the 2026-12-05 meeting-108 wording) with the plugin's one opinion. */
export function replyBrief({ blind, review, response, facts }) {
  const r = parseResponse(response);
  const item = '答复 1（结果题）\n你的原质疑：' + review + '\n作者回应：' + r.stance + '\n作者理由：' + r.reason + '\n'
    + (r.stance === '部分承认' ? '作者保留：' + r.kept + '\n' : '') + '\n';
  return '作者对你的以下质疑没有完全承认（坚持或部分承认）。请结合原文和作者理由，对每一项作一次答复，不要求继续坚持。\n'
    + '作者部分承认时，只判断作者保留的部分：保留部分站得住就撤回；保留部分仍有你质疑的问题，或带来新的问题，才仍坚持。\n'
    + FACT_RULE
    + '每个编号恰好一次，只选撤回或仍坚持；理由必须引用可见的完整事实编号。\n'
    + '仍坚持时，分歧类型只选事实口径、推理或预测。数字、单位、口径等纯事实争执归为事实口径，待来源核对；不要冒充预测争议。\n'
    + '只有双方在同一可观察量、同一窗口上作出互斥预测时才选预测，并明确可观察量、我的预测和判定数据。'
    + '判定数据用一行写明数据名称、发布方和可判定日期，日期用YYYY-MM-DD；不要把普通概率差异说成互斥。\n'
    + '撤回不写分歧类型；非预测不写预测字段。只输出分段中文，不输出JSON或代码围栏。格式：\n'
    + '【答复 1】撤回／仍坚持\n理由：……（引用事实编号）\n分歧类型：事实口径／推理／预测\n可观察量：……\n我的预测：……\n'
    + '判定数据：数据名称；发布方：……；可判定日期：YYYY-MM-DD\n\n'
    + '作者的完整答案：\n' + blind + '\n\n' + facts + '\n\n待答复的未完全承认项：\n' + item;
}
