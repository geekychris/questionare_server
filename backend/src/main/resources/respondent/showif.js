// Show-if rules for surveys. Mirrors ShowIfEvaluator.java; both run src/test/resources/showif-cases.json.
// A question is visible when it has no rule, or its parent is visible and the rule holds.

export const OPS = ['eq', 'neq', 'in', 'answered'];

/** A value as a trimmed string; numbers lose a trailing ".0". */
export function norm(v) {
  if (v === null || v === undefined) return '';
  if (typeof v === 'number') return Number.isInteger(v) ? String(v) : String(v);
  return String(v).trim();
}

/** An answer or rule value as a list of normalised, non-empty strings. */
export function strings(v) {
  if (v === null || v === undefined) return [];
  const list = Array.isArray(v) ? v : [v];
  return list.map(norm).filter((s) => s !== '');
}

export function holds(cond, answer) {
  const have = strings(answer);
  switch (cond.op) {
    case 'answered': return have.length > 0;
    case 'eq': return have.includes(norm(cond.value));
    case 'neq': return !have.includes(norm(cond.value));
    case 'in': { const want = strings(cond.value); return have.some((h) => want.includes(h)); }
    default: return false;
  }
}

/** The set of visible qids. `answers` maps qid to a string, number or array. */
export function visibleSet(questions, answers) {
  const visible = new Set();
  for (const q of questions) {
    const c = q.showIf;
    if (!c || !c.qid) visible.add(q.qid);
    else if (visible.has(c.qid) && holds(c, answers[c.qid])) visible.add(q.qid);
  }
  return visible;
}

const VALUED = new Set(['SINGLE_CHOICE', 'MULTIPLE_CHOICE', 'OTHER', 'YES_NO', 'RATING', 'NPS']);
const CHOICE = new Set(['SINGLE_CHOICE', 'MULTIPLE_CHOICE', 'OTHER']);

/** Indexes of questions whose rule is invalid (same rules as the server). */
export function invalidRules(questions) {
  const position = new Map(questions.map((q, i) => [q.qid, i]));
  const bad = [];
  questions.forEach((q, i) => {
    const c = q.showIf;
    if (!c || !c.qid) return;
    if (!position.has(c.qid) || c.qid === q.qid || position.get(c.qid) > i) { bad.push(i); return; }
    const parent = questions[position.get(c.qid)];
    if (!OPS.includes(c.op)) { bad.push(i); return; }
    if (c.op === 'answered') return;
    if (!VALUED.has(parent.type)) { bad.push(i); return; }
    const vals = c.op === 'in' ? strings(c.value) : [norm(c.value)];
    if (vals.length === 0 || vals.some((v) => v === '')) { bad.push(i); return; }
    if (parent.type === 'YES_NO' && !vals.every((v) => v === 'yes' || v === 'no')) { bad.push(i); return; }
    if (CHOICE.has(parent.type) && Array.isArray(parent.options)) {
      const codes = parent.options.map((o) => (typeof o === 'string' ? o : o.value));
      if (!vals.every((v) => codes.includes(v))) bad.push(i);
    }
  });
  return bad;
}
