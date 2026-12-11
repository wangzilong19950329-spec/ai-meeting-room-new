// Review → response → reviewer reply, by the Java rules (CruxPeerDiscussion, CruxPeerParser): only a review that finds
// a problem asks the author to respond; an author who insists or partly concedes (naming what is kept) gets one reply
// from the reviewer (withdraw / still insist, with the kind of dispute, and for a forecast dispute the observable, the
// reviewer's own forecast and the data that settles it); each author's answer ends in one class.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { reviewVerdict, parseResponse, parseReply, participants, classify } from '../lib/peer.mjs';

const review = verdict => `【审查 结果题】结论：${verdict}\n说明：F-1 与 F-4 不支持这样的偏移。`;
const response = (stance, kept) => `【回应 1】${stance}\n理由：F-2 说明动量偏弱。${kept ? `\n保留：${kept}` : ''}`;
const withdraw = '【答复 1】撤回\n理由：作者用 F-2 解释清楚了。';
const reasoning = '【答复 1】仍坚持\n理由：保留部分仍与 F-4 矛盾。\n分歧类型：推理';
const forecast = '【答复 1】仍坚持\n理由：F-9 的波动率不支持。\n分歧类型：预测\n可观察量：20 个交易日后的收盘价\n我的预测：落在 C 档\n判定数据：日K收盘价；发布方：上海证券交易所；可判定日期：2027-01-08';

test('the review verdict', () => {
  assert.equal(reviewVerdict(review('没问题')), '没问题');
  assert.equal(reviewVerdict(review('有问题')), '有问题');
  assert.equal(reviewVerdict('随便说说'), null);
});

test('a response: concede, insist, or partly concede naming what is kept', () => {
  assert.deepEqual(parseResponse(response('承认')), { stance: '承认', reason: 'F-2 说明动量偏弱。', kept: null, error: null });
  assert.equal(parseResponse(response('坚持')).error, null);
  assert.equal(parseResponse(response('部分承认', 'C 档 40% 不变')).kept, 'C 档 40% 不变');
  assert.match(parseResponse(response('部分承认')).error, /保留/, 'a partial concession must say what it keeps');
  assert.match(parseResponse('【回应 1】同意\n理由：好。').error, /承认、部分承认或坚持/);
  assert.match(parseResponse('【回应 1】坚持').error, /理由/);
  assert.match(parseResponse('我坚持原判断。').error, /【回应 1】/);
});

test('a reviewer reply: withdraw, or still insist with the kind of dispute', () => {
  assert.deepEqual(parseReply(withdraw), { reply: '撤回', reason: '作者用 F-2 解释清楚了。', disputeType: null, observable: null, prediction: null, resolvingData: null, error: null });
  assert.equal(parseReply(reasoning).disputeType, '推理');
  const f = parseReply(forecast);
  assert.equal(f.error, null);
  assert.deepEqual([f.observable, f.prediction], ['20 个交易日后的收盘价', '落在 C 档']);
  assert.match(parseReply('【答复 1】仍坚持\n理由：不对。').error, /分歧类型只能为事实口径、推理或预测/);
  assert.match(parseReply('【答复 1】仍坚持\n理由：不对。\n分歧类型：立场').error, /分歧类型只能为事实口径、推理或预测/);
  assert.match(parseReply(forecast.replace(/\n判定数据：.*/, '')).error, /判定数据/);
  assert.match(parseReply(forecast.replace('可判定日期：2027-01-08', '可判定日期：下个月')).error, /可判定日期/);
  assert.match(parseReply(forecast.replace('可判定日期：2027-01-08', '可判定日期：2027-02-30')).error, /可判定日期无效/);
  assert.match(parseReply(forecast.replace('发布方：上海证券交易所；', '')).error, /发布方/);
  assert.match(parseReply('【答复 1】同意\n理由：好。').error, /撤回或仍坚持/);
});

const REVIEWS = { 甲: '乙', 乙: '丙', 丙: '甲' };
const stages = (reviews, responses = {}, replies = {}) => {
  const accepted = {};
  for (const [reviewer, v] of Object.entries(reviews)) accepted[`review:${reviewer}`] = review(v);
  for (const [author, r] of Object.entries(responses)) accepted[`response:${author}`] = r;
  for (const [reviewer, r] of Object.entries(replies)) accepted[`reply:${reviewer}`] = r;
  return accepted;
};

test('who acts in each stage', () => {
  const a = stages({ 甲: '没问题', 乙: '有问题', 丙: '有问题' }, { 丙: response('承认'), 甲: response('坚持') });
  assert.deepEqual(participants(a, 'blind'), ['甲', '乙', '丙']);
  assert.deepEqual(participants(a, 'review'), ['甲', '乙', '丙']);
  assert.deepEqual(participants(a, 'response'), ['甲', '丙'], 'only authors whose review found a problem');
  assert.deepEqual(participants(a, 'reply'), ['丙'], 'only reviewers whose author insisted or partly conceded');
});

test('each author ends in one class, as Java maps it', () => {
  const cases = [
    [{ 甲: '没问题' }, {}, {}, '乙', '经审查成立'],
    [{ 甲: '有问题' }, { 乙: response('承认') }, {}, '乙', '经审查修正'],
    [{ 甲: '有问题' }, { 乙: response('坚持') }, { 甲: withdraw }, '乙', '经审查成立'],
    [{ 甲: '有问题' }, { 乙: response('坚持') }, { 甲: reasoning }, '乙', '最终分歧'],
    [{ 甲: '有问题' }, { 乙: response('部分承认', 'C 档') }, { 甲: withdraw }, '乙', '经审查修正'],
    [{ 甲: '有问题' }, { 乙: response('部分承认', 'C 档') }, { 甲: forecast }, '乙', '最终分歧'],
    [{ 甲: '有问题' }, {}, {}, '乙', '未回应'],
    [{}, {}, {}, '乙', '未审'],
  ];
  for (const [reviews, responses, replies, author, expected] of cases)
    assert.equal(classify(stages(reviews, responses, replies), author, REVIEWS), expected, JSON.stringify([reviews, responses, Object.keys(replies)]));
});
