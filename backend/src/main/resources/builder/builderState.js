// Survey builder state: a pure reducer over the survey document ({sections: [{questions: [...]}]}) the
// /api/surveys API reads and writes. No DOM here, so it is tested on its own.
import { invalidRules } from '/r/assets/showif.js';

export const TYPES = [
  { type: 'SINGLE_CHOICE', label: 'Single choice' },
  { type: 'MULTIPLE_CHOICE', label: 'Multiple choice' },
  { type: 'RATING', label: 'Rating' },
  { type: 'NPS', label: 'NPS (0-10)' },
  { type: 'SHORT_TEXT', label: 'Short text' },
  { type: 'LONG_TEXT', label: 'Long text' },
  { type: 'YES_NO', label: 'Yes / no' },
  { type: 'DATE', label: 'Date' },
  { type: 'OTHER', label: 'Other (please specify)' },
];

const CHOICE = new Set(['SINGLE_CHOICE', 'MULTIPLE_CHOICE', 'OTHER']);
const RESERVED = new Set(['submission_id', 'campaign_id', 'survey_id', 'survey_version', 'submitted_at', 'respondent', 'question', 'value', 'type', 'id']);

export const isChoice = (type) => CHOICE.has(type);

export function newId() {
  const c = globalThis.crypto;
  if (c && c.randomUUID) return c.randomUUID();
  const h = () => Math.floor(Math.random() * 0x10000).toString(16).padStart(4, '0');
  return `${h()}${h()}-${h()}-4${h().slice(1)}-a${h().slice(1)}-${h()}${h()}${h()}`;
}

/** snake_case from text, like the server's MachineNames.fromText. */
export function slug(text, position = 1) {
  let s = String(text || '').normalize('NFKD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/['’`]/g, '');
  s = s.replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '');
  if (!s) return 'question_' + position;
  if (/^[0-9]/.test(s)) s = 'q_' + s;
  s = s.slice(0, 40).replace(/_+$/, '');
  return RESERVED.has(s) ? ('q_' + s).slice(0, 40) : s;
}

export function uniqueName(base, used) {
  if (!used.has(base)) return base;
  for (let n = 2; ; n++) {
    const suffix = '_' + n;
    const cand = base.slice(0, 40 - suffix.length).replace(/_+$/, '') + suffix;
    if (!used.has(cand)) return cand;
  }
}

export function emptyDoc(title = '') {
  return { title, intro: '', status: 'DRAFT', editable: true, sections: [{ title: '', questions: [] }] };
}

export function newQuestion(type) {
  const q = { qid: newId(), machineName: null, type, text: '', required: false, showIf: null, config: null, options: [] };
  if (isChoice(type)) {
    q.options = type === 'OTHER'
      ? [{ value: 'option_1', text: 'Option 1' }, { value: 'other', text: 'Other (please specify)', allowOther: true }]
      : [{ value: 'option_1', text: 'Option 1' }, { value: 'option_2', text: 'Option 2' }];
  }
  if (type === 'RATING') q.config = { max: 5 };
  return q;
}

export const flatten = (doc) => doc.sections.flatMap((s) => s.questions);

/** Where a question is: {si, qi} or null. */
export function locate(doc, qid) {
  for (let si = 0; si < doc.sections.length; si++) {
    const qi = doc.sections[si].questions.findIndex((q) => q.qid === qid);
    if (qi >= 0) return { si, qi };
  }
  return null;
}

/** Questions a show-if rule on `qid` may point at: everything before it. */
export function earlierQuestions(doc, qid) {
  const all = flatten(doc);
  const at = all.findIndex((q) => q.qid === qid);
  return all.slice(0, Math.max(at, 0));
}

function clone(doc) { return JSON.parse(JSON.stringify(doc)); }

/** Drops show-if rules that no longer point at an earlier question (after a delete or a move). */
function sanitize(doc) {
  const all = flatten(doc);
  const bad = new Set(invalidRules(all.map((q) => ({ ...q, options: q.options }))));
  all.forEach((q, i) => {
    if (!q.showIf) return;
    const p = all.findIndex((x) => x.qid === q.showIf.qid);
    if (p < 0 || p >= i) q.showIf = null;
    else if (bad.has(i) && (q.showIf.op !== 'answered')) q.showIf = null;
  });
  return doc;
}

function allNames(doc, except) {
  return new Set(flatten(doc).filter((q) => q.qid !== except && q.machineName).map((q) => q.machineName));
}

/** Question text edits generate the machine name once (never again) so exports keep their columns. */
function ensureName(doc, q) {
  if (q.machineName || !q.text.trim()) return;
  q.machineName = uniqueName(slug(q.text, flatten(doc).indexOf(q) + 1), allNames(doc, q.qid));
}

function move(list, from, to) {
  const [x] = list.splice(from, 1);
  list.splice(to, 0, x);
}

/** Applies an action; returns a new document (the input is not changed). */
export function reduce(state, action) {
  const doc = clone(state);
  const q = action.qid ? flatten(doc).find((x) => x.qid === action.qid) : null;
  switch (action.type) {
    case 'setTitle': doc.title = action.title; break;
    case 'setIntro': doc.intro = action.intro; break;
    case 'addSection': doc.sections.splice(action.index ?? doc.sections.length, 0, { title: '', questions: [] }); break;
    case 'removeSection':
      if (doc.sections.length > 1) doc.sections.splice(action.si, 1);
      break;
    case 'moveSection': move(doc.sections, action.from, action.to); sanitize(doc); break;
    case 'setSectionTitle': doc.sections[action.si].title = action.title; break;
    case 'addQuestion': {
      const nq = newQuestion(action.qtype);
      const list = doc.sections[action.si].questions;
      list.splice(action.index ?? list.length, 0, nq);
      break;
    }
    case 'removeQuestion': {
      const at = locate(doc, action.qid);
      if (at) doc.sections[at.si].questions.splice(at.qi, 1);
      sanitize(doc);
      break;
    }
    case 'duplicateQuestion': {
      const at = locate(doc, action.qid);
      if (!at) break;
      const copy = clone(doc.sections[at.si].questions[at.qi]);
      copy.qid = newId();
      copy.machineName = null;
      copy.showIf = null;
      doc.sections[at.si].questions.splice(at.qi + 1, 0, copy);
      ensureName(doc, copy);
      break;
    }
    case 'setText': if (q) { q.text = action.text; ensureName(doc, q); } break;
    case 'setRequired': if (q) q.required = !!action.required; break;
    case 'setType': if (q) {
      const wasChoice = isChoice(q.type);
      const fresh = newQuestion(action.qtype);
      q.type = action.qtype;
      if (!isChoice(action.qtype)) q.options = [];
      else if (!wasChoice) q.options = fresh.options;
      else if (action.qtype === 'OTHER') {
        if (!q.options.some((o) => o.allowOther)) q.options.push({ value: uniqueName('other', new Set(q.options.map((o) => o.value))), text: 'Other (please specify)', allowOther: true });
      } else q.options = q.options.filter((o) => !o.allowOther || false).length >= 2 ? q.options.filter((o) => !o.allowOther) : fresh.options;
      q.config = fresh.config;
      // rules that looked at this question's old kind of answer no longer make sense
      doc.sections.forEach((s) => s.questions.forEach((x) => { if (x.showIf && x.showIf.qid === q.qid) x.showIf = null; }));
    } break;
    case 'setConfig': if (q) q.config = { ...(q.config || {}), ...action.config }; break;
    case 'setMachineName': if (q) q.machineName = action.name; break;
    case 'addOption': if (q) {
      const n = q.options.length + 1;
      const used = new Set(q.options.map((o) => o.value));
      const o = { value: uniqueName('option_' + n, used), text: 'Option ' + n };
      const otherAt = q.options.findIndex((x) => x.allowOther);
      q.options.splice(otherAt >= 0 ? otherAt : q.options.length, 0, o);
    } break;
    case 'setOptionText': if (q) {
      const o = q.options[action.oi];
      o.text = action.text;
      // The value code is made once from the text typed while it is still the placeholder, then never changes.
      if (!o.locked && !o.allowOther && /^option_\d+(_\d+)?$/.test(o.value) && action.text.trim()) {
        const used = new Set(q.options.filter((x) => x !== o).map((x) => x.value));
        o.value = uniqueName(slug(action.text, action.oi + 1), used);
        o.locked = true;
      }
    } break;
    case 'removeOption': if (q) {
      q.options.splice(action.oi, 1);
      sanitize(doc);
    } break;
    case 'moveOption': if (q) move(q.options, action.from, action.to); break;
    case 'setShowIf': if (q) { q.showIf = action.rule || null; } break;
    case 'moveQuestion': {
      const { from, to } = action; // {si, qi} each; `to` is the index in the target list after removal
      const [m] = doc.sections[from.si].questions.splice(from.qi, 1);
      doc.sections[to.si].questions.splice(to.qi, 0, m);
      sanitize(doc);
      break;
    }
    case 'moveUp':
    case 'moveDown': {
      const at = locate(doc, action.qid);
      if (!at) break;
      const list = doc.sections[at.si].questions;
      const delta = action.type === 'moveUp' ? -1 : 1;
      const target = at.qi + delta;
      if (target >= 0 && target < list.length) move(list, at.qi, target);
      else {
        // across a section boundary: join the neighbouring section's end/start
        const nsi = at.si + delta;
        if (nsi < 0 || nsi >= doc.sections.length) break;
        const [m] = list.splice(at.qi, 1);
        doc.sections[nsi].questions.splice(delta < 0 ? doc.sections[nsi].questions.length : 0, 0, m);
      }
      sanitize(doc);
      break;
    }
    case 'replace': return action.doc;
    default: throw new Error('unknown action ' + action.type);
  }
  return doc;
}

/** Problems found client-side, as [{path, message}] (the server checks the same things). */
export function validate(doc) {
  const out = [];
  if (!doc.title || !doc.title.trim()) out.push({ path: 'title', message: 'Give the survey a title.' });
  const names = new Map();
  const all = [];
  doc.sections.forEach((s, si) => s.questions.forEach((q, qi) => all.push({ q, p: `sections[${si}].questions[${qi}]` })));
  all.forEach(({ q, p }) => {
    if (!q.text.trim()) out.push({ path: p + '.text', message: 'Write the question.' });
    if (isChoice(q.type)) {
      if (q.options.length < 2) out.push({ path: p + '.options', message: 'Add at least 2 options.' });
      q.options.forEach((o, oi) => { if (!o.text.trim()) out.push({ path: `${p}.options[${oi}].text`, message: 'Option text is empty.' }); });
      if (q.type === 'OTHER' && !q.options.some((o) => o.allowOther)) out.push({ path: p + '.options', message: 'Needs an "other" option.' });
    }
    if (q.type === 'RATING' && q.config && ![5, 10].includes(q.config.max)) out.push({ path: p + '.config.max', message: 'Rating is 1-5 or 1-10.' });
    if (q.machineName) {
      if (names.has(q.machineName)) out.push({ path: p + '.machineName', message: 'Machine name already used.' });
      names.set(q.machineName, true);
    }
  });
  invalidRules(all.map(({ q }) => q)).forEach((i) => out.push({ path: all[i].p + '.showIf', message: 'Show-if must point at an earlier question with a valid value.' }));
  return out;
}

/** The document to PUT: transient fields (locked) removed. */
export function toApi(doc) {
  const d = clone(doc);
  d.sections.forEach((s) => s.questions.forEach((q) => q.options.forEach((o) => { delete o.locked; if (!o.allowOther) delete o.allowOther; })));
  return d;
}
