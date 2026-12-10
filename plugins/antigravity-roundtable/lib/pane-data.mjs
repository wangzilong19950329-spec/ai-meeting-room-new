// Data for the side pane, built from the meeting files the server writes (meeting.json, events.jsonl,
// hook-verdicts.jsonl) and the meeting material (outcome.json, <seat>.prompt.txt, <seat>.system.txt).
// Ported from the v3 prototype's build_data.py; it also works mid-meeting (texts not submitted yet are null) and
// names the model each seat actually ran on, as the hook saw it.
import { readFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { MEMBERS, REVIEWS, SEAT_AGENTS, SEAT_TIERS } from './meeting-config.mjs';

const FACT_LINE = /^([FLG]-\d+) \[([^\]]+)\] (.*)$/;
const FACT_ID = /(?<![A-Za-z0-9])([FLG]-\d+)(?!\d)/g;
const escapeRegExp = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

const readJsonl = path => existsSync(path)
  ? readFileSync(path, 'utf8').split('\n').filter(line => line.trim()).flatMap(line => { try { return [JSON.parse(line)]; } catch { return []; } })
  : [];

/** The first line where every option label carries a percentage (a prose line that only mentions a revision is skipped). */
function distribution(text, outcome) {
  for (const line of text.split('\n')) {
    const values = outcome.options.map(o => {
      const m = line.match(new RegExp(escapeRegExp(o.label) + '[^0-9]{0,6}?(\\d+(?:\\.\\d+)?)\\s*%'));
      return m ? Number(m[1]) : null;
    });
    if (values.every(v => v !== null)) return values;
  }
  return null;
}

/** The seat token a member's tool call carried: logged by the hook, or read from the call's arguments. */
function tokenOf(verdict) {
  if (verdict.token) return verdict.token;
  try { return JSON.parse(verdict.args || '{}').Arguments?.token ?? null; } catch { return null; }
}

/**
 * @param {{stateDir: string, dataDir: string}} where meeting files and meeting material
 * @returns {object} {empty: true} before the meeting starts, else
 *   {status, outcome, members, facts, timeline, modelsSeen}
 */
export function buildPaneData({ stateDir, dataDir }) {
  const meetingFile = join(stateDir, 'meeting.json');
  if (!existsSync(meetingFile)) return { empty: true };
  const meeting = JSON.parse(readFileSync(meetingFile, 'utf8'));
  const events = readJsonl(join(stateDir, 'events.jsonl'));
  const hooks = readJsonl(join(stateDir, 'hook-verdicts.jsonl'));
  const read = name => readFileSync(join(dataDir, name), 'utf8');
  const outcome = JSON.parse(read('outcome.json'));
  const texts = meeting.accepted || {};

  const facts = new Map(), seen = new Map();
  for (const m of MEMBERS) {
    for (const line of read(`${m}.prompt.txt`).split('\n')) {
      const x = line.match(FACT_LINE);
      if (!x) continue;
      if (!facts.has(x[1])) facts.set(x[1], { id: x[1], status: x[2], text: x[3] });
      if (!seen.has(x[1])) seen.set(x[1], []);
      seen.get(x[1]).push(m);
    }
  }
  const cites = new Map();
  for (const [key, text] of Object.entries(texts)) {
    const [stage, m] = key.split(':');
    for (const id of new Set([...String(text).matchAll(FACT_ID)].map(x => x[1]))) {
      if (!cites.has(id)) cites.set(id, {});
      (cites.get(id)[m] ||= []).push(stage);
    }
  }
  for (const [id, fact] of facts) { fact.seenBy = seen.get(id); fact.citedBy = cites.get(id) || {}; }

  const modelOf = {};
  for (const h of hooks) {
    if (!h.member) continue;
    const seat = meeting.tokens?.[tokenOf(h)];
    if (seat && h.model) modelOf[seat.member] = h.model;
  }

  const members = MEMBERS.map(m => {
    const blind = texts[`blind:${m}`] ?? null, review = texts[`review:${m}`] ?? null, response = texts[`response:${m}`] ?? null;
    return {
      m,
      role: read(`${m}.system.txt`).trim(),
      prompt: read(`${m}.prompt.txt`),
      agent: SEAT_AGENTS[m],
      blind: blind === null ? null : distribution(blind, outcome),
      revised: response !== null && /修订后的(结果题|分布)/.test(response) ? distribution(response, outcome) : null,
      stance: response === null ? null : (response.match(/【回应 1】\s*(承认|部分承认|坚持)/) || [])[1] ?? null,
      reviews: REVIEWS[m],
      texts: { blind, review, response },
      tier: SEAT_TIERS[SEAT_AGENTS[m]],
      model: modelOf[m] ?? null,
    };
  });

  return {
    status: { stage: meeting.stage ?? null, done: !!meeting.done },
    outcome,
    members,
    facts: [...facts.values()],
    timeline: events.map(e => ({ at: e.at, type: e.type, stage: e.stage ?? null, member: e.member ?? null, part: e.part ?? null,
      of: e.of ?? null, accepted: e.accepted ?? null, pooled: e.pooled ?? null })),
    modelsSeen: [...new Set(hooks.filter(h => h.member && h.model).map(h => h.model))].sort(),
  };
}
