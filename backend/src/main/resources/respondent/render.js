// The respondent survey renderer. /r/<token> (respond.js) and the builder's live preview both call
// renderSurvey(), so the preview is exactly what respondents get. Plain DOM, no dependencies.
import { visibleSet } from './showif.js';

function make(doc, tag, attrs, text) {
  const e = doc.createElement(tag);
  if (attrs) for (const k of Object.keys(attrs)) e.setAttribute(k, attrs[k]);
  if (text !== undefined && text !== null) e.textContent = text;
  return e;
}

/**
 * @param root  element to render into (emptied first)
 * @param form  {title, description, sections:[{title, questions:[{qid,id?,text,type,required,showIf,config,options}]}]}
 * @param opts  {onSubmit(answers) -> Promise<{ok, title?, message?}>, onChange?(), initial?: answers to fill in,
 *              honeypot?: add the hidden bot-trap field, document?}
 * @returns {{answers(): object, collectAnswers(): array, fill(list): void, honeypot(): string, visible(): Set<string>, goTo(i): void, page(): number}}
 */
export function renderSurvey(root, form, opts = {}) {
  const doc = opts.document || root.ownerDocument;
  root.textContent = '';
  const wrap = make(doc, 'div', { class: 'survey' });
  wrap.appendChild(make(doc, 'h1', null, form.title));
  if (form.description) wrap.appendChild(make(doc, 'p', { class: 'description' }, form.description));

  const sections = (form.sections || []).filter((s) => s.questions && s.questions.length);
  const all = sections.flatMap((s) => s.questions);
  const f = make(doc, 'form', { novalidate: '' });
  const progress = make(doc, 'p', { class: 'progress', 'aria-live': 'polite' });
  f.appendChild(progress);
  const pages = [];
  const fieldsets = new Map();
  let uid = 0;

  sections.forEach((s, pi) => {
    const page = make(doc, 'section', { class: 'page', 'data-page': String(pi) });
    if (s.title) page.appendChild(make(doc, 'h2', null, s.title));
    s.questions.forEach((q) => {
      const n = all.indexOf(q) + 1;
      const fs = make(doc, 'fieldset', { class: 'question', 'data-qid': q.qid, 'data-type': q.type });
      const legend = make(doc, 'legend', null, n + '. ' + q.text);
      if (q.required) legend.appendChild(make(doc, 'span', { class: 'req', title: 'required' }, ' *'));
      fs.appendChild(legend);
      fs.appendChild(control(doc, q, 'q' + (++uid)));
      fs.appendChild(make(doc, 'p', { class: 'error', role: 'alert', hidden: '' }));
      page.appendChild(fs);
      fieldsets.set(q.qid, fs);
    });
    pages.push(page);
    f.appendChild(page);
  });

  let trap = null;
  if (opts.honeypot) {
    // Bots fill every field; people never see this one (moved off screen, not focusable).
    const hp = make(doc, 'div', { class: 'hp', 'aria-hidden': 'true' });
    trap = make(doc, 'input', { type: 'text', name: 'website', tabindex: '-1', autocomplete: 'off' });
    hp.appendChild(trap);
    f.appendChild(hp);
  }
  const nav = make(doc, 'div', { class: 'nav' });
  const back = make(doc, 'button', { type: 'button', class: 'secondary', 'data-act': 'back' }, 'Back');
  const next = make(doc, 'button', { type: 'button', 'data-act': 'next' }, 'Next');
  const submit = make(doc, 'button', { type: 'submit', 'data-act': 'submit' }, 'Submit');
  nav.append(back, next, submit);
  const status = make(doc, 'p', { class: 'status', role: 'status' });
  f.append(nav, status);
  wrap.appendChild(f);
  root.appendChild(wrap);

  let current = 0;

  function readAnswers() {
    const out = {};
    for (const q of all) {
      const v = valueOf(fieldsets.get(q.qid), q);
      if (v !== null) out[q.qid] = v;
    }
    return out;
  }

  function visible() { return visibleSet(all, readAnswers()); }

  function pageVisible(pi, vis) { return sections[pi].questions.some((q) => vis.has(q.qid)); }

  function refresh() {
    const vis = visible();
    for (const q of all) fieldsets.get(q.qid).hidden = !vis.has(q.qid);
    const shown = sections.map((_, i) => i).filter((i) => pageVisible(i, vis));
    if (!shown.includes(current)) current = shown.find((i) => i >= current) ?? shown[shown.length - 1] ?? 0;
    pages.forEach((p, i) => { p.hidden = i !== current; });
    const pos = shown.indexOf(current);
    back.hidden = pos <= 0;
    next.hidden = pos >= shown.length - 1;
    submit.hidden = pos < shown.length - 1;
    progress.textContent = shown.length > 1 ? 'Page ' + (pos + 1) + ' of ' + shown.length : '';
    progress.hidden = shown.length <= 1;
    return { vis, shown };
  }

  /** Marks unanswered required questions on a page; returns the first one's qid or null. */
  function check(pi, vis) {
    let first = null;
    for (const q of sections[pi].questions) {
      const fs = fieldsets.get(q.qid);
      const err = fs.querySelector('.error');
      let msg = '';
      if (vis.has(q.qid)) {
        const v = valueOf(fs, q);
        if (q.required && v === null) msg = 'This question is required.';
        else if (v !== null && otherMissing(fs, q)) msg = 'Please specify your answer.';
      }
      err.textContent = msg;
      err.hidden = msg === '';
      if (msg && first === null) first = q.qid;
    }
    return first;
  }

  function step(delta) {
    const { vis, shown } = refresh();
    if (delta > 0 && check(current, vis)) return;
    const pos = shown.indexOf(current) + delta;
    if (pos >= 0 && pos < shown.length) { current = shown[pos]; refresh(); }
  }

  back.addEventListener('click', () => step(-1));
  next.addEventListener('click', () => step(1));
  f.addEventListener('input', () => { refresh(); if (opts.onChange) opts.onChange(); });
  f.addEventListener('change', () => { refresh(); if (opts.onChange) opts.onChange(); });
  f.addEventListener('submit', (ev) => {
    ev.preventDefault();
    const { vis, shown } = refresh();
    for (const pi of shown) {
      if (check(pi, vis)) { current = pi; refresh(); return; }
    }
    const answers = collect(all, fieldsets, vis);
    if (!opts.onSubmit) return;
    submit.disabled = true;
    status.textContent = 'Sending…';
    Promise.resolve(opts.onSubmit(answers)).then((r) => {
      if (r && r.ok) { wrap.textContent = ''; wrap.appendChild(make(doc, 'h1', null, r.title || 'Thank you!')); wrap.appendChild(make(doc, 'p', null, (r.message) || 'Your answers have been recorded.')); }
      else { submit.disabled = false; status.textContent = (r && r.message) || 'Something went wrong.'; }
    }).catch(() => { submit.disabled = false; status.textContent = 'Network error, please try again.'; });
  });

  /** Fills the controls from submission-shaped answers (a saved draft, or what was sent before). */
  function fill(list) {
    const byId = new Map(all.map((q) => [q.id, q]));
    for (const a of list || []) {
      const q = byId.get(a.questionId);
      if (!q) continue;
      const fs = fieldsets.get(q.qid);
      const valueOfOption = (id) => { const o = (q.options || []).find((x) => x.id === id); return o ? o.value : undefined; };
      const check = (v) => { const i = [...fs.querySelectorAll('input:not(.other)')].find((x) => x.value === String(v)); if (i) i.checked = true; };
      switch (q.type) {
        case 'SHORT_TEXT': case 'LONG_TEXT': case 'DATE': {
          const el = fs.querySelector('input,textarea');
          if (el) el.value = a.text != null ? a.text : (a.value != null ? a.value : '');
          break;
        }
        case 'MULTIPLE_CHOICE':
          (a.optionIds || []).forEach((id) => check(valueOfOption(id)));
          break;
        case 'SINGLE_CHOICE': case 'OTHER': {
          check(valueOfOption(a.optionId));
          const other = fs.querySelector('input.other');
          if (other && a.otherText) other.value = a.otherText;
          break;
        }
        default:
          if (a.value != null) check(a.value);
      }
    }
    refresh();
  }
  if (opts.initial) fill(opts.initial);

  refresh();
  return {
    answers: readAnswers,
    collectAnswers: () => collect(all, fieldsets, visible()),
    fill,
    honeypot: () => (trap ? trap.value : ''),
    visible,
    page: () => current,
    goTo(i) { current = i; refresh(); },
  };
}

function control(doc, q, id) {
  const group = make(doc, 'div', { class: 'control control-' + q.type.toLowerCase() });
  switch (q.type) {
    case 'SHORT_TEXT':
      group.appendChild(make(doc, 'input', { type: 'text', name: id, maxlength: '500', autocomplete: 'off' }));
      break;
    case 'LONG_TEXT':
      group.appendChild(make(doc, 'textarea', { name: id, maxlength: '2000', rows: '4' }));
      break;
    case 'DATE':
      group.appendChild(make(doc, 'input', { type: 'date', name: id }));
      break;
    case 'YES_NO':
      for (const [v, t] of [['yes', 'Yes'], ['no', 'No']]) group.appendChild(choice(doc, 'radio', id, v, t));
      break;
    case 'RATING': {
      const max = (q.config && q.config.max) === 10 ? 10 : 5;
      group.setAttribute('role', 'radiogroup');
      const scale = make(doc, 'div', { class: 'scale' });
      for (let i = 1; i <= max; i++) scale.appendChild(scaleButton(doc, id, i));
      group.appendChild(scale);
      break;
    }
    case 'NPS': {
      group.setAttribute('role', 'radiogroup');
      const scale = make(doc, 'div', { class: 'scale nps' });
      for (let i = 0; i <= 10; i++) scale.appendChild(scaleButton(doc, id, i));
      group.appendChild(scale);
      const ends = make(doc, 'p', { class: 'scale-ends' });
      ends.append(make(doc, 'span', null, 'Not at all likely'), make(doc, 'span', null, 'Extremely likely'));
      group.appendChild(ends);
      break;
    }
    case 'MULTIPLE_CHOICE':
      for (const o of q.options || []) group.appendChild(choice(doc, 'checkbox', id, o.value, o.text));
      break;
    case 'SINGLE_CHOICE':
    case 'OTHER':
    default:
      for (const o of q.options || []) {
        const label = choice(doc, 'radio', id, o.value, o.text);
        group.appendChild(label);
        if (o.allowOther) {
          label.querySelector('input').setAttribute('data-other', '1');
          group.appendChild(make(doc, 'input', { type: 'text', class: 'other', name: id + '-other', maxlength: '500', 'aria-label': 'Please specify', placeholder: 'Please specify', hidden: '' }));
        }
      }
  }
  return group;
}

function choice(doc, type, name, value, text) {
  const label = make(doc, 'label', { class: 'option' });
  label.appendChild(make(doc, 'input', { type, name, value }));
  label.appendChild(doc.createTextNode(' ' + text));
  return label;
}

function scaleButton(doc, name, n) {
  const label = make(doc, 'label', { class: 'scale-btn' });
  label.appendChild(make(doc, 'input', { type: 'radio', name, value: String(n) }));
  label.appendChild(make(doc, 'span', null, String(n)));
  return label;
}

/** The answer in a question's fieldset: string, number, array (multiple choice) or null when blank. */
function valueOf(fs, q) {
  const inputs = fs.querySelectorAll('input:not(.other), textarea');
  switch (q.type) {
    case 'SHORT_TEXT': case 'LONG_TEXT': case 'DATE': {
      const v = (fs.querySelector('input,textarea').value || '').trim();
      return v === '' ? null : v;
    }
    case 'MULTIPLE_CHOICE': {
      const v = [...inputs].filter((i) => i.checked).map((i) => i.value);
      return v.length ? v : null;
    }
    case 'RATING': case 'NPS': {
      const c = [...inputs].find((i) => i.checked);
      return c ? Number(c.value) : null;
    }
    default: {
      const c = [...inputs].find((i) => i.checked);
      const other = fs.querySelector('input.other');
      if (other) other.hidden = !(c && c.hasAttribute('data-other'));
      return c ? c.value : null;
    }
  }
}

function otherMissing(fs, q) {
  const other = fs.querySelector('input.other');
  if (!other) return false;
  const c = fs.querySelector('input[data-other]:checked');
  return !!c && other.value.trim() === '';
}

/** The answers in submission shape: one entry per visible, answered question. */
function collect(all, fieldsets, vis) {
  const out = [];
  for (const q of all) {
    if (!vis.has(q.qid)) continue;
    const fs = fieldsets.get(q.qid);
    const v = valueOf(fs, q);
    if (v === null) continue;
    const a = { qid: q.qid, questionId: q.id };
    const byValue = (val) => { const o = (q.options || []).find((x) => x.value === val); return o ? o.id : undefined; };
    switch (q.type) {
      case 'SHORT_TEXT': case 'LONG_TEXT': a.text = v; break;
      case 'MULTIPLE_CHOICE': a.optionIds = v.map(byValue); break;
      case 'SINGLE_CHOICE': a.optionId = byValue(v); break;
      case 'OTHER': {
        a.optionId = byValue(v);
        const other = fs.querySelector('input.other');
        if (other && !other.hidden) a.otherText = other.value.trim();
        break;
      }
      default: a.value = String(v);
    }
    out.push(a);
  }
  return out;
}
