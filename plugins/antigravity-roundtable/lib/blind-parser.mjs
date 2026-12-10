// Blind-answer parser: a line-for-line port of the Java SectionedChineseAnswerParser.blind (commit 1d22a03).
// It reads member prose without an extraction model and reports every defect at once, plus, for a failing answer,
// every line it did not read, so the member's one rewrite can fix them all.
//
// Java and JavaScript text handling differ in ways that change verdicts, so the Java behaviour is spelled out:
// - Java's \s is ASCII only ([ \t\n\x0B\f\r]); JavaScript's also matches U+00A0, U+3000 and more.
// - Java's (?m)^ also starts a line after \u0085 and never between \r and \n.
// - Java's trim() drops chars <= U+0020; strip() and isBlank() use Character.isWhitespace. JavaScript's trim() is
//   neither (it drops U+00A0 and U+2029 but keeps U+001C).
// Parity with Java is tested on synthetic edge cases and on every stored blind reply of meetings 108 and 110.

const JAVA_SPACE = '[ \\t\\n\\x0B\\f\\r]';
// Java (?m)^ : start of input, after \n, \u0085, U+2028, U+2029, or after a \r that is not followed by \n.
const LINE_START = '(?:(?<![\\s\\S])|(?<=[\\n\\u0085\\u2028\\u2029])|(?<=\\r)(?!\\n))';
const FIELD_NAMES = '理由|依据|我的预测|什么情况说明我错了|对结果题的影响|重要性';
const HEADING_BODY = '[ \\t]*【([^】]+)】([^\\r\\n]*)';
const FIELD_BODY = `[ \\t]*(${FIELD_NAMES})[：:][ \\t]*`;

const HEADING_FIND = () => new RegExp(LINE_START + HEADING_BODY, 'g');
const HEADING_AT_START = new RegExp('^' + HEADING_BODY);
const HEADING_WHOLE = new RegExp('^' + HEADING_BODY + '$');
const FIELD_FIND = () => new RegExp(LINE_START + FIELD_BODY, 'g');
const FIELD_AT_START = new RegExp('^' + FIELD_BODY);
const MD_HEADING = /^[ \t]*#{1,6}[ \t]+/;
const BULLET_FIELD = new RegExp(`^[ \\t]*[-*+][ \\t]+(?=(?:${FIELD_NAMES})[：:])`);
const DRIVER_WHOLE = new RegExp(`^驱动${JAVA_SPACE}*([0-9]+)$`);
const FACT = () => /(?<![A-Za-z0-9])([FLG])[-－]([0-9]+)(?![0-9])/g;
const PERCENT = () => new RegExp(`([^ \\t\\n\\x0B\\f\\r　：:]+)[：:][ \\t]*([+-]?[0-9]+(?:\\.[0-9]+)?)%`, 'g');
const LETTER_OR_DIGIT = /[\p{L}\p{Nd}]/u;

export const DRIVER_FIELDS = ['依据', '我的预测', '什么情况说明我错了', '对结果题的影响', '重要性'];
export const UNREAD_INTRO =
  '以下文字程序没有读到（程序只读【结果题】【驱动 N】标题行，以及标题下要求的“字段名：”之后的内容）：';
const UNREAD_LINE_CHARS = 120;

/** Java String.trim(): drops leading and trailing chars <= U+0020. */
export function javaTrim(s) {
  let start = 0, end = s.length;
  while (start < end && s.charCodeAt(start) <= 0x20) start++;
  while (end > start && s.charCodeAt(end - 1) <= 0x20) end--;
  return s.slice(start, end);
}

/** Java Character.isWhitespace: space, line and paragraph separators except no-break spaces, and \t-\r, \u001C-\u001F. */
function javaWhitespace(c) {
  if ((c >= 0x09 && c <= 0x0d) || (c >= 0x1c && c <= 0x20)) return true;
  if (c === 0x00a0 || c === 0x2007 || c === 0x202f) return false;
  return c === 0x1680 || (c >= 0x2000 && c <= 0x200a) || c === 0x2028 || c === 0x2029 || c === 0x205f || c === 0x3000;
}

/** Java String.strip(). */
function javaStrip(s) {
  let start = 0, end = s.length;
  while (start < end && javaWhitespace(s.charCodeAt(start))) start++;
  while (end > start && javaWhitespace(s.charCodeAt(end - 1))) end--;
  return s.slice(start, end);
}

/** Java String.isBlank(). */
export function javaBlank(s) {
  for (let i = 0; i < s.length; i++) if (!javaWhitespace(s.charCodeAt(i))) return false;
  return true;
}

/** Fact ids in order of first appearance, with a full-width hyphen read as "-". */
export function factIds(text) {
  const ids = new Set();
  for (const m of String(text ?? '').matchAll(FACT())) ids.add(`${m[1]}-${m[2]}`);
  return [...ids];
}

function normalizeLabel(label) {
  return label.replaceAll('跌幅超过', '跌超').replaceAll('涨幅超过', '涨超')
    .replaceAll('下跌', '跌').replaceAll('上涨', '涨').replaceAll('在±', '±')
    .replaceAll('－', '–').replaceAll('-', '–').replaceAll('%–', '–');
}

/** Five-bin percentages from the 结果题 heading line, normalised to sum 1. */
export function probabilities(text, outcome, errors) {
  const values = new Map();
  for (const m of text.matchAll(PERCENT())) {
    const label = normalizeLabel(m[1]);
    const value = Number(m[2]);
    if (values.has(label)) errors.push(`结果题区间 ${label} 重复`);
    values.set(label, value);
    if (!Number.isFinite(value) || value < 0 || value > 100) errors.push('结果题概率必须在 0–100% 之间');
  }
  const result = {};
  let sum = 0;
  for (const option of outcome.options) {
    const key = normalizeLabel(option.label);
    const value = values.get(key);
    values.delete(key);
    if (value === undefined) errors.push(`结果题缺少区间 ${option.label} 的百分比`);
    else {
      result[option.id] = value;
      sum += value;
    }
  }
  if (values.size) errors.push('结果题含有未知区间：' + [...values.keys()].join('、'));
  if (!Number.isFinite(sum) || sum < 99 - 1e-9 || sum > 101 + 1e-9) errors.push('结果题五档概率之和必须为 100±1%');
  if (sum > 0 && Number.isFinite(sum)) for (const key of Object.keys(result)) result[key] = result[key] / sum;
  return result;
}

function reasons(text, ids) {
  return [{ text, factIds: ids, use: '依据' }];
}

function requireField(fields, field, subject, errors) {
  if (!fields.has(field) || javaBlank(fields.get(field))) errors.push(`${subject} 缺少${field}`);
}

/** Field name -> trimmed text up to the next field; a repeated field is a defect and the later text wins. */
function fieldsOf(body, subject, errors) {
  const fields = new Map();
  let previous = null, start = 0;
  for (const m of body.matchAll(FIELD_FIND())) {
    if (previous !== null) fields.set(previous, javaTrim(body.slice(start, m.index)));
    const field = m[1];
    if (fields.has(field) || field === previous) errors.push(`${subject} ${field} 重复`);
    previous = field;
    start = m.index + m[0].length;
  }
  if (previous !== null) fields.set(previous, javaTrim(body.slice(start)));
  return fields;
}

function sections(text) {
  const result = [];
  let previous = null, start = 0;
  for (const m of text.matchAll(HEADING_FIND())) {
    if (previous) previous.body = text.slice(start, m.index);
    previous = { heading: javaTrim(m[1]), firstLine: javaTrim(m[2]), body: '' };
    result.push(previous);
    start = m.index + m[0].length;
  }
  if (previous) previous.body = text.slice(start);
  return result;
}

/**
 * Markdown layer (Java 2128f6f, written from meeting 108's Sonnet answers and frozen by user decision 2026-12-07):
 * bold and bullets are removed, a Markdown heading that wraps a 【】 heading is unwrapped, and any other Markdown
 * heading is dropped with the lines under it. It must not grow more variants.
 */
function markdownLines(reply) {
  const lines = [];
  if (!reply) return lines;
  let outsideSection = false, pos = 0;
  while (pos < reply.length) {
    const nl = reply.indexOf('\n', pos);
    const hasCr = nl > pos && reply[nl - 1] === '\r';
    const lineEnd = nl === -1 ? reply.length : (hasCr ? nl - 1 : nl);
    const line = reply.slice(pos, lineEnd);
    const ending = nl === -1 ? '' : (hasCr ? '\r\n' : '\n');
    pos = nl === -1 ? reply.length : nl + 1;

    const clean = line.replaceAll('**', '').replaceAll('__', '');
    const heading = MD_HEADING.exec(clean);
    let kept;
    if (heading) {
      const rest = clean.slice(heading[0].length);
      outsideSection = !HEADING_WHOLE.test(rest);
      kept = outsideSection ? null : rest;
    } else if (HEADING_WHOLE.test(clean)) {
      outsideSection = false;
      kept = clean;
    } else {
      kept = outsideSection ? null : clean;
    }
    lines.push({ raw: line, kept: kept === null ? null : kept.replace(BULLET_FIELD, ''), ending });
  }
  return lines;
}

/**
 * A line is read when it is a 【结果题】 or 【驱动 N】 heading, or lies in a field that section uses (理由 for 结果题,
 * the five driver fields for a driver). Lines without any letter or digit are not listed.
 */
function unread(lines) {
  const result = [];
  let sectionFields = new Set(), reading = false;
  for (const line of lines) {
    if (!LETTER_OR_DIGIT.test(line.raw)) continue;
    let read = false;
    if (line.kept !== null) {
      const heading = HEADING_AT_START.exec(line.kept);
      const field = FIELD_AT_START.exec(line.kept);
      if (heading) {
        const name = javaTrim(heading[1]);
        sectionFields = name === '结果题' ? new Set(['理由']) : DRIVER_WHOLE.test(name) ? new Set(DRIVER_FIELDS) : new Set();
        reading = false;
        read = sectionFields.size > 0;
      } else if (field) {
        reading = sectionFields.has(field[1]);
        read = reading;
      } else {
        read = reading;
      }
    }
    if (!read) {
      const text = javaStrip(line.raw);
      result.push(text.length > UNREAD_LINE_CHARS ? text.slice(0, UNREAD_LINE_CHARS) : text);
    }
  }
  return result;
}

/**
 * Parses one blind answer. Returns {answers, drivers, error, defects}: defects is every defect joined by "；" (null
 * when the answer is valid); error adds, for a failing answer, the lines the parser did not read.
 * @param {string} reply the member's reply
 * @param {{id: string, options: {id: string, label: string}[]}} outcome the outcome question
 * @param {Set<string>} visibleFacts fact ids this member was shown
 * @param {string|number|null} memberId used in driver ids ("<memberId>-D<n>")
 */
export function parseBlind(reply, outcome, visibleFacts, memberId) {
  const errors = [];
  const lines = markdownLines(reply);
  const all = sections(lines.filter(l => l.kept !== null).map(l => l.kept + l.ending).join(''));
  const outcomes = [], driverSections = [];
  for (const section of all) {
    if (section.heading === '结果题') outcomes.push(section);
    else if (DRIVER_WHOLE.test(section.heading)) driverSections.push(section);
    else errors.push(`不认识的标题【${section.heading}】`);
  }
  if (outcomes.length !== 1) errors.push(`结果题必须恰好出现一次，当前 ${outcomes.length} 次`);
  if (driverSections.length < 3 || driverSections.length > 5) errors.push('驱动必须为 3–5 个');
  for (const id of factIds(reply)) if (!visibleFacts.has(id)) errors.push(`事实 ${id} 不存在或对你不可见`);

  const drivers = [], numbers = new Set(), falsifiers = [];
  driverSections.forEach((section, i) => {
    const n = DRIVER_WHOLE.exec(section.heading)[1];
    const subject = `驱动 ${n}`;
    const repeated = numbers.has(n);
    numbers.add(n);
    if (repeated || String(i + 1) !== n) errors.push(`${subject} 编号须从 1 连续且不重复`);
    if (javaBlank(section.firstLine)) errors.push(`${subject} 缺少主张`);
    const fields = fieldsOf(section.body, subject, errors);
    for (const field of DRIVER_FIELDS) requireField(fields, field, subject, errors);
    const ids = factIds(fields.get('依据'));
    if (!ids.length) errors.push(`${subject} 依据缺少事实编号`);
    const importance = fields.get('重要性') ?? '';
    const validImportance = /^[1-5]$/.test(importance);
    if (!validImportance) errors.push(`${subject} 重要性必须为 1–5 的整数`);
    const driver = {
      id: `${memberId}-D${n}`,
      claim: javaTrim(section.firstLine),
      factIds: ids,
      basis: fields.get('依据') ?? null,
      prediction: fields.get('我的预测') ?? null,
      falsifier: fields.get('什么情况说明我错了') ?? null,
      outcomeImpact: fields.get('对结果题的影响') ?? null,
    };
    if (validImportance) driver.importance = Number(importance);
    drivers.push(driver);
    if (fields.has('什么情况说明我错了')) falsifiers.push(fields.get('什么情况说明我错了'));
  });

  const answers = [];
  if (outcomes.length) {
    const section = outcomes[0];
    const fields = fieldsOf(section.body, '结果题', errors);
    requireField(fields, '理由', '结果题', errors);
    const reason = fields.get('理由') ?? '';
    const ids = factIds(reason);
    if (!ids.length) errors.push('结果题理由缺少事实编号');
    answers.push({
      questionId: outcome.id ?? null,
      probabilities: probabilities(section.firstLine, outcome, errors),
      reasons: reasons(reason, ids),
      falsifier: falsifiers.join('；'),
    });
  }
  const defects = errors.length ? errors.join('；') : null;
  const notRead = errors.length ? unread(lines) : [];
  const error = defects === null || !notRead.length ? defects : `${defects}；${UNREAD_INTRO}\n${notRead.join('\n')}\n`;
  return { answers, drivers, error, defects };
}
