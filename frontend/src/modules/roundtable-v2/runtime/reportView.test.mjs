import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { buildRoundtableV2Report } from './reportView.mjs'

const fixture = id => JSON.parse(readFileSync(
  new URL(`../../../../scripts/fixtures/roundtable-v2-meeting-${id}.json`, import.meta.url), 'utf8'))
const modelNames = { b6465a2d: 'DeepSeek v4-pro', '406a987f': 'GPT-5.6 luna' }
const report = id => { const f = fixture(id); return buildRoundtableV2Report(f.v2, f.meeting, { modelNames }) }

// Meeting 100 (gold, two rounds, the ETF seat never answered) is the case the user asked to be able to audit.
test('meeting 100: the program marks the seven places a human should check', () => {
  const flags = report(100).flags
  assert.equal(flags.length, 7, flags.map(f => f.text).join('\n'))
  for (const part of ['全程没有作答', '全部改成了技术派分析师上一轮的选项', '第 2 轮再估作答无效', '从分歧到一致，又回到分歧',
    '互换了立场', 'G-12 是一直没能核实的缺口', 'G-12 和 G-16 的原文里都是 146.21']) {
    assert.ok(flags.some(f => f.text.includes(part)), `missing: ${part}`)
  }
  assert.deepEqual(['bad', 'warn', 'info'].map(level => flags.filter(f => f.level === level).length), [1, 5, 1])
})

test('meeting 99: a gap cited by several members is marked once per fact, not once per citation', () => {
  const flags = report(99).flags
  assert.equal(flags.length, 4, flags.map(f => f.text).join('\n'))
  for (const part of ['在对照上一版把', '把结果题移动了 5 个百分点，没写理由', 'G-1 是一直没能核实的缺口', 'G-2 是一直没能核实的缺口']) {
    assert.ok(flags.some(f => f.text.includes(part)), `missing: ${part}`)
  }
})

test('the evolution table shows each stage and what happened between stages', () => {
  const evolution = report(100).evolution
  assert.deepEqual(evolution.stages, ['盲答', '第 1 轮再估', '第 2 轮再估'])
  const row = qid => evolution.rows.find(r => r.qid === qid)
  assert.equal(row('Q4').path, '分歧 → 一致 → 分歧')
  assert.equal(row('Q3').path, '')
  assert.deepEqual(row('Q1').cells[0], { split: true, groups: [
    { label: '维持当前利率水平不变', names: ['技术'] }, { label: '累计加息至少25个基点', names: ['宏观'] }] })
  assert.deepEqual(row('Q1').events[0], ['交锋：技术质询宏观，宏观部分接受'])
  assert.deepEqual(row('Q3').events[0], ['红队：技术站在反方攻击'])
  assert.ok(row('Q4').events[1].includes('核验：G-16 原文一致'), row('Q4').events[1].join(' | '))
  assert.ok(row('Q4').events[1].includes('核验：G-12 原文没找到'), row('Q4').events[1].join(' | '))
})

test('the summary counts conclusions, disputes, changes, gaps and flags', () => {
  assert.deepEqual(report(100).counts, { conclusions: 3, disputes: 1, changes: 1, gaps: 24, flags: 7 })
})

test('the header names each model and marks a member that never answered, in plain words', () => {
  const members = report(100).header.members
  assert.deepEqual(members.map(m => [m.name, m.model, m.downReason]), [
    ['宏观对冲基金经理', 'DeepSeek v4-pro', ''],
    ['技术派分析师', 'GPT-5.6 luna', ''],
    ['国内黄金ETF基金经理', 'DeepSeek v4-pro', '模型调用失败']
  ])
})

test('a fact keeps the tier it ended with, not the one its id suggests', () => {
  const r = report(100)
  assert.equal(r.tierOf('G-16'), 'F')
  assert.equal(r.tierOf('G-12'), 'G')
  assert.equal(r.tierOf('L-2'), 'L')
})

test('a member track runs from research through every round, with each change and its reason', () => {
  const track = report(100).tracks['宏观对冲基金经理']
  assert.deepEqual(track.map(item => item.title), ['自主取证', '盲答', '参与交锋', '第 1 轮再估', '他引用的事实被回原文核验', '第 2 轮再估'])
  const round1 = track.find(item => item.title === '第 1 轮再估')
  assert.deepEqual(round1.lines.filter(l => l.changed).map(l => l.qid), ['Q1', 'Q2', 'Q4'])
  assert.ok(round1.lines.filter(l => l.changed).every(l => l.changeReason), 'every change carries its reason')
  assert.equal(track.find(item => item.title === '参与交锋').exams.length, 2)
  assert.equal(track.find(item => item.title === '第 2 轮再估').fallback, true)
})

test('the outcome block pools the members and keeps each member distribution', () => {
  const outcome = report(99).outcome
  assert.deepEqual(outcome.pooled.map(o => Math.round(o.mean * 10000) / 10000), [0.0833, 0.2667, 0.3567, 0.2267, 0.0667])
  assert.equal(outcome.members.length, 3)
  assert.equal(report(100).outcome, null)
})

test('the process includes the second round when there was one', () => {
  const titles = report(100).process.map(step => step.title)
  assert.ok(titles.includes('第二轮：补证后再交锋、再估'), titles.join(' | '))
  assert.ok(!report(99).process.map(step => step.title).includes('第二轮：补证后再交锋、再估'))
})
