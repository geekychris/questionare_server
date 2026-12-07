// The survey builder page (/builder): one page to make a survey. Vanilla ES modules, no framework.
// builderState.js holds the editing rules, dragReorder.js the drag and drop, preview.js the live preview.
import { TYPES, isChoice, reduce, validate, toApi, flatten, earlierQuestions, emptyDoc } from '/builder/assets/builderState.js';
import { enableDragReorder } from '/builder/assets/dragReorder.js';
import { createPreview } from '/builder/assets/preview.js';

const TYPE_LABEL = Object.fromEntries(TYPES.map((t) => [t.type, t.label]));

/** Creates an element: h('div', {class: 'x', onclick: fn}, child, 'text'...). */
function h(doc, tag, attrs, ...kids) {
  const e = doc.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'value') e.value = v;
    else if (v === true) e.setAttribute(k, '');
    else e.setAttribute(k, String(v));
  }
  for (const k of kids.flat()) if (k !== null && k !== undefined && k !== false) e.append(k.nodeType ? k : doc.createTextNode(String(k)));
  return e;
}

/**
 * @param root the element to build the page in
 * @param deps {fetch, search, navigate, debounceMs, preview}: all optional, for tests
 * @returns {{ready: Promise, doc(): object, flush(): Promise}}
 */
export function mountBuilder(root, deps = {}) {
  const document = root.ownerDocument;
  const el = (tag, attrs, ...kids) => h(document, tag, attrs, ...kids);
  const doFetch = deps.fetch || globalThis.fetch.bind(globalThis);
  const navigate = deps.navigate || ((u) => globalThis.location.assign(u));
  const debounceMs = deps.debounceMs ?? 800;
  const params = new URLSearchParams(deps.search ?? globalThis.location.search);

  let doc = null;
  let frozen = new Set();       // qids whose machine names are fixed (published before)
  let saveState = 'saved';      // saved | dirty | saving | invalid | error
  let saveMessage = '';
  let serverErrors = [];
  let timer = null;
  let saving = null;
  let csrf = null;
  let preview = deps.preview || null;
  let dragOff = null;

  // ---- API

  async function api(method, url, body) {
    const headers = { Accept: 'application/json' };
    if (method !== 'GET') {
      if (!csrf) {
        const r = await doFetch('/api/csrf', { credentials: 'same-origin', headers });
        csrf = await r.json();
      }
      headers[csrf.headerName] = csrf.token;
    }
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const res = await doFetch(url, { method, credentials: 'same-origin', headers, body: body === undefined ? undefined : JSON.stringify(body) });
    let data = null;
    try { data = await res.json(); } catch (e) { /* no body */ }
    return { ok: res.ok, status: res.status, data };
  }

  // ---- state changes

  function change(action, opts = {}) {
    if (!doc.editable) return;
    doc = reduce(doc, action);
    saveState = 'dirty';
    serverErrors = [];
    schedule();
    if (opts.rerender === false) { refreshStatus(); } else render();
    if (preview) preview.update(doc);
  }

  function schedule() {
    clearTimeout(timer);
    timer = setTimeout(save, debounceMs);
  }

  async function save() {
    clearTimeout(timer);
    if (!doc.editable || saveState === 'saved') return;
    if (saving) { await saving; if (saveState === 'saved') return; }
    if (validate(doc).length) { saveState = 'invalid'; refreshStatus(); return; }
    saveState = 'saving';
    refreshStatus();
    saving = (async () => {
      const sent = JSON.stringify(toApi(doc));
      const r = await api('PUT', `/api/surveys/${doc.id}/draft`, JSON.parse(sent));
      if (r.ok) {
        syncServer(r.data);
        saveState = saveState === 'dirty' ? 'dirty' : 'saved'; // a change made while saving stays dirty
        saveMessage = '';
      } else if (r.status === 400 && r.data && r.data.errors) {
        serverErrors = r.data.errors;
        saveState = 'error';
        saveMessage = 'The server rejected the draft.';
      } else {
        saveState = 'error';
        saveMessage = (r.data && (r.data.message || r.data.error)) || `Save failed (HTTP ${r.status})`;
      }
      refreshStatus();
    })();
    await saving;
    saving = null;
    if (saveState === 'dirty') schedule();
  }

  /** Takes what the server generated (machine names, option codes) without re-rendering the fields being typed in. */
  function syncServer(saved) {
    const byQid = new Map(flatten(saved).map((q) => [q.qid, q]));
    for (const q of flatten(doc)) {
      const s = byQid.get(q.qid);
      if (!s) continue;
      q.machineName = s.machineName;
      q.options.forEach((o, i) => { if (s.options[i]) o.value = s.options[i].value; });
    }
    doc.everPublished = saved.everPublished;
    doc.latestPublishedVersion = saved.latestPublishedVersion;
    refreshChips();
  }

  // ---- rendering

  function allErrors() {
    return [...validate(doc), ...serverErrors];
  }

  function errorFor(path) {
    return allErrors().filter((e) => e.path === path).map((e) => e.message).join(' ');
  }

  const errSlot = (path) => el('div', { class: 'field-error', 'data-err-path': path, role: 'alert' }, errorFor(path));

  function refreshStatus() {
    const errs = allErrors();
    root.querySelectorAll('[data-err-path]').forEach((n) => { n.textContent = errorFor(n.getAttribute('data-err-path')); });
    const state = root.querySelector('.savestate');
    if (state) {
      state.textContent = { saved: 'All changes saved', dirty: 'Unsaved changes…', saving: 'Saving…', invalid: `Fix ${errs.length} problem(s) to save`, error: saveMessage || 'Not saved' }[saveState];
    }
    const pub = root.querySelector('button[data-act=publish]');
    if (pub) pub.disabled = errs.length > 0 || !doc.editable || saveState === 'saving';
    const list = root.querySelector('.errors');
    if (list) {
      list.replaceChildren(...errs.slice(0, 8).map((e) => el('li', null, e.message)));
      list.hidden = errs.length === 0;
    }
  }

  function refreshChips() {
    root.querySelectorAll('[data-chip-for]').forEach((n) => {
      const q = flatten(doc).find((x) => x.qid === n.getAttribute('data-chip-for'));
      if (!q) return;
      if (n.tagName === 'INPUT') n.value = q.machineName || ''; else n.textContent = q.machineName || '(set when you write the question)';
    });
  }

  function render() {
    if (dragOff) { dragOff(); dragOff = null; }
    const focus = document.activeElement && document.activeElement.getAttribute && document.activeElement.getAttribute('data-focus-key');
    root.replaceChildren();
    if (!doc) return;
    const readonly = !doc.editable;

    const top = el('div', { class: 'topbar' },
      el('nav', null, el('a', { href: '/' }, '← Surveys'), el('a', { href: '/campaigns' }, 'Campaigns')),
      el('span', { class: 'badge ' + (doc.status === 'PUBLISHED' ? 'published' : '') }, `${doc.status === 'PUBLISHED' ? 'Published' : 'Draft'} · version ${doc.versionNo}`),
      el('span', { class: 'savestate', 'aria-live': 'polite' }, ''),
      el('span', { class: 'spacer' }),
      el('button', { type: 'button', 'data-act': 'duplicate', onclick: duplicate }, 'Duplicate'),
      readonly ? el('button', { type: 'button', class: 'primary', 'data-act': 'new-version', onclick: newVersion }, 'Edit as new version')
        : el('button', { type: 'button', class: 'primary', 'data-act': 'publish', onclick: publish }, 'Publish'));
    root.append(top);

    const layout = el('div', { class: 'layout' });
    const editor = el('div', { class: 'editor' + (readonly ? ' readonly' : '') });
    if (readonly) {
      editor.append(el('div', { class: 'banner' }, `Version ${doc.versionNo} is published and can't be changed. Responses record the version they were answered on. `,
        el('strong', null, 'Edit as new version'), ' makes a draft that keeps every question id and machine name.'));
    }
    editor.append(el('ul', { class: 'errors', hidden: true }));
    editor.append(el('div', { class: 'meta' },
      el('label', { class: 'field', for: 'sv-title' }, 'Survey title'),
      el('input', { type: 'text', id: 'sv-title', class: 'title', 'data-focus-key': 'title', maxlength: 255, value: doc.title, placeholder: 'e.g. Event feedback',
        oninput: (e) => change({ type: 'setTitle', title: e.target.value }, { rerender: false }) }),
      errSlot('title'),
      el('label', { class: 'field', for: 'sv-intro' }, 'Introduction (shown above the first question)'),
      el('textarea', { id: 'sv-intro', rows: 2, 'data-focus-key': 'intro', maxlength: 2000, value: doc.intro || '',
        oninput: (e) => change({ type: 'setIntro', intro: e.target.value }, { rerender: false }) })));

    doc.sections.forEach((s, si) => editor.append(sectionEl(s, si)));
    if (!readonly) {
      editor.append(el('button', { type: 'button', 'data-act': 'add-section', onclick: () => change({ type: 'addSection' }) }, '+ Add section (new page)'));
    }
    layout.append(editor);

    const pane = el('div', { class: 'previewpane' }, el('h2', null, 'Live preview (as respondents see it on a phone)'),
      el('iframe', { class: 'phone', title: 'Survey preview', src: '/builder/assets/previewFrame.html', 'data-preview': true }));
    layout.append(pane);
    root.append(layout);

    if (!deps.preview) {
      const frame = pane.querySelector('iframe');
      preview = createPreview(frame);
      preview.update(doc);
    }
    dragOff = enableDragReorder(editor, {
      listSelector: '.q-list', itemSelector: '.q-card', handleSelector: '.handle',
      onMove: ({ from, to }) => change({ type: 'moveQuestion', from, to }),
    });
    refreshStatus();
    if (focus) {
      const again = root.querySelector(`[data-focus-key="${focus}"]`);
      if (again) again.focus();
    }
  }

  function sectionEl(s, si) {
    const n = doc.sections.length;
    const sec = el('section', { class: 'section', 'data-si': si });
    sec.append(el('div', { class: 'sec-head' },
      el('strong', null, n > 1 ? `Page ${si + 1}` : 'Questions'),
      el('input', { type: 'text', 'aria-label': 'Section title', placeholder: 'Section title (optional)', maxlength: 255, value: s.title || '', 'data-focus-key': 's' + si,
        oninput: (e) => change({ type: 'setSectionTitle', si, title: e.target.value }, { rerender: false }) }),
      el('button', { type: 'button', class: 'icon', title: 'Move section up', 'aria-label': 'Move section up', disabled: si === 0, onclick: () => change({ type: 'moveSection', from: si, to: si - 1 }) }, '↑'),
      el('button', { type: 'button', class: 'icon', title: 'Move section down', 'aria-label': 'Move section down', disabled: si === n - 1, onclick: () => change({ type: 'moveSection', from: si, to: si + 1 }) }, '↓'),
      el('button', { type: 'button', class: 'icon', title: 'Remove section', 'aria-label': 'Remove section', disabled: n === 1, onclick: () => {
        if (!s.questions.length || (deps.confirm || globalThis.confirm)('Remove this section and its questions?')) change({ type: 'removeSection', si });
      } }, '✕')));
    const list = el('div', { class: 'q-list', 'data-si': si });
    s.questions.forEach((q, qi) => list.append(questionEl(q, si, qi)));
    sec.append(list);
    const picker = el('select', { 'aria-label': 'Question type' }, TYPES.map((t) => el('option', { value: t.type }, t.label)));
    sec.append(el('div', { class: 'add-row' }, picker,
      el('button', { type: 'button', 'data-act': 'add-question', onclick: () => change({ type: 'addQuestion', si, qtype: picker.value }) }, '+ Add question')));
    return sec;
  }

  function questionEl(q, si, qi) {
    const all = flatten(doc);
    const number = all.findIndex((x) => x.qid === q.qid) + 1;
    const path = `sections[${si}].questions[${qi}]`;
    const locked = !doc.editable || frozen.has(q.qid);
    const card = el('div', { class: 'q-card', 'data-qid': q.qid });
    card.append(el('div', { class: 'q-head' },
      el('span', { class: 'handle', title: 'Drag to reorder', 'aria-hidden': 'true' }, '⠿'),
      el('span', { class: 'qnum' }, `Q${number}`),
      el('select', { 'aria-label': 'Question type', onchange: (e) => change({ type: 'setType', qid: q.qid, qtype: e.target.value }) },
        TYPES.map((t) => el('option', { value: t.type, selected: t.type === q.type }, t.label))),
      el('label', null, el('input', { type: 'checkbox', checked: q.required, onchange: (e) => change({ type: 'setRequired', qid: q.qid, required: e.target.checked }, { rerender: false }) }), ' Required'),
      el('span', { class: 'q-actions' },
        el('button', { type: 'button', class: 'icon', 'data-act': 'up', title: 'Move up', 'aria-label': 'Move up', onclick: () => change({ type: 'moveUp', qid: q.qid }) }, '↑'),
        el('button', { type: 'button', class: 'icon', 'data-act': 'down', title: 'Move down', 'aria-label': 'Move down', onclick: () => change({ type: 'moveDown', qid: q.qid }) }, '↓'),
        el('button', { type: 'button', class: 'icon', title: 'Duplicate question', 'aria-label': 'Duplicate question', onclick: () => change({ type: 'duplicateQuestion', qid: q.qid }) }, '⧉'),
        el('button', { type: 'button', class: 'icon', 'data-act': 'remove', title: 'Delete question', 'aria-label': 'Delete question', onclick: () => change({ type: 'removeQuestion', qid: q.qid }) }, '✕'))));
    const body = el('div', { class: 'q-body' });
    body.append(el('input', { type: 'text', class: 'qtext', 'aria-label': 'Question text', placeholder: 'Question', maxlength: 255, value: q.text, 'data-focus-key': 'q-' + q.qid,
      oninput: (e) => { change({ type: 'setText', qid: q.qid, text: e.target.value }, { rerender: false }); refreshChips(); } }), errSlot(path + '.text'));
    body.append(el('div', null, el('span', { class: 'muted' }, 'Machine name: '),
      locked ? el('code', { class: 'chip locked', 'data-chip-for': q.qid, title: 'Used as the column name in exports; fixed once published.' }, q.machineName || '(set when you write the question)')
        : el('input', { type: 'text', class: 'chip', 'data-chip-for': q.qid, 'aria-label': 'Machine name', maxlength: 40, value: q.machineName || '', placeholder: 'set when you write the question',
          title: 'Used as the column name in exports; fixed once published.',
          oninput: (e) => change({ type: 'setMachineName', qid: q.qid, name: e.target.value || null }, { rerender: false }) }),
      errSlot(path + '.machineName')));
    if (isChoice(q.type)) body.append(optionsEl(q, path));
    if (q.type === 'RATING') {
      body.append(el('label', { class: 'field' }, 'Scale ', el('select', { 'aria-label': 'Rating scale', onchange: (e) => change({ type: 'setConfig', qid: q.qid, config: { max: Number(e.target.value) } }) },
        el('option', { value: 5, selected: (q.config && q.config.max) !== 10 }, '1 to 5'), el('option', { value: 10, selected: q.config && q.config.max === 10 }, '1 to 10'))), errSlot(path + '.config.max'));
    }
    if (q.type === 'NPS') body.append(el('p', { class: 'muted' }, 'Scale 0 to 10: "How likely are you to recommend…"'));
    body.append(showIfEl(q, path));
    card.append(body);
    return card;
  }

  function optionsEl(q, path) {
    const ul = el('ul', { class: 'opts' });
    q.options.forEach((o, oi) => {
      ul.append(el('li', null,
        el('input', { type: 'text', 'aria-label': `Option ${oi + 1}`, maxlength: 255, value: o.text, 'data-focus-key': `o-${q.qid}-${oi}`,
          oninput: (e) => change({ type: 'setOptionText', qid: q.qid, oi, text: e.target.value }, { rerender: false }) }),
        o.allowOther ? el('span', { class: 'muted' }, 'asks for text') : null,
        el('button', { type: 'button', class: 'icon', 'aria-label': 'Move option up', disabled: oi === 0, onclick: () => change({ type: 'moveOption', qid: q.qid, from: oi, to: oi - 1 }) }, '↑'),
        el('button', { type: 'button', class: 'icon', 'aria-label': 'Remove option', onclick: () => change({ type: 'removeOption', qid: q.qid, oi }) }, '✕')));
    });
    return el('div', null, ul, errSlot(path + '.options'),
      el('button', { type: 'button', 'data-act': 'add-option', onclick: () => change({ type: 'addOption', qid: q.qid }) }, '+ Add option'));
  }

  function showIfEl(q, path) {
    const earlier = earlierQuestions(doc, q.qid);
    if (!earlier.length) return el('span');
    const rule = q.showIf;
    const parent = rule ? earlier.find((x) => x.qid === rule.qid) : null;
    const wrap = el('div', { class: 'showif' }, 'Show this question: ');
    wrap.append(el('select', { 'aria-label': 'Show-if question', onchange: (e) => {
      const p = earlier.find((x) => x.qid === e.target.value);
      if (!p) return change({ type: 'setShowIf', qid: q.qid, rule: null });
      change({ type: 'setShowIf', qid: q.qid, rule: defaultRule(p) });
    } }, el('option', { value: '' }, 'always'),
      earlier.map((x, i) => el('option', { value: x.qid, selected: parent && parent.qid === x.qid }, `only if Q${i + 1}: ${(x.text || '(untitled)').slice(0, 40)}`))));
    if (parent) {
      const valued = isChoice(parent.type) || ['YES_NO', 'RATING', 'NPS'].includes(parent.type);
      wrap.append(el('select', { 'aria-label': 'Show-if operator', onchange: (e) => change({ type: 'setShowIf', qid: q.qid, rule: e.target.value === 'answered' ? { qid: parent.qid, op: 'answered' } : { qid: parent.qid, op: e.target.value, value: rule.value ?? firstValue(parent) } }) },
        valued ? el('option', { value: 'eq', selected: rule.op === 'eq' }, 'is') : null,
        valued ? el('option', { value: 'neq', selected: rule.op === 'neq' }, 'is not') : null,
        el('option', { value: 'answered', selected: rule.op === 'answered' }, 'is answered')));
      if (rule.op === 'eq' || rule.op === 'neq') {
        wrap.append(el('select', { 'aria-label': 'Show-if value', onchange: (e) => change({ type: 'setShowIf', qid: q.qid, rule: { qid: parent.qid, op: rule.op, value: e.target.value } }) },
          valueChoices(parent).map(([v, t]) => el('option', { value: v, selected: String(rule.value) === String(v) }, t))));
      }
    }
    wrap.append(errSlot(path + '.showIf'));
    return wrap;
  }

  function valueChoices(p) {
    if (p.type === 'YES_NO') return [['yes', 'Yes'], ['no', 'No']];
    if (p.type === 'NPS') return Array.from({ length: 11 }, (_, i) => [String(i), String(i)]);
    if (p.type === 'RATING') return Array.from({ length: (p.config && p.config.max) || 5 }, (_, i) => [String(i + 1), String(i + 1)]);
    return p.options.map((o) => [o.value, o.text || o.value]);
  }
  const firstValue = (p) => (valueChoices(p)[0] || [''])[0];
  const defaultRule = (p) => (isChoice(p.type) || ['YES_NO', 'RATING', 'NPS'].includes(p.type) ? { qid: p.qid, op: 'eq', value: firstValue(p) } : { qid: p.qid, op: 'answered' });

  // ---- buttons

  async function publish() {
    await save();
    if (allErrors().length) return;
    const r = await api('POST', `/api/surveys/${doc.id}/publish`);
    if (r.ok) { load(r.data); } else if (r.status === 400 && r.data && r.data.errors) { serverErrors = r.data.errors; saveState = 'error'; saveMessage = 'Cannot publish yet.'; render(); }
    else { saveState = 'error'; saveMessage = (r.data && (r.data.message || r.data.error)) || 'Publish failed'; refreshStatus(); }
  }

  async function newVersion() {
    const r = await api('POST', `/api/surveys/${doc.id}/versions`);
    if (r.ok) load(r.data);
  }

  async function duplicate() {
    await save();
    const r = await api('POST', `/api/surveys/${doc.id}/duplicate`);
    if (r.ok) navigate(`/builder?id=${r.data.id}`);
  }

  function load(d) {
    doc = d;
    frozen = d.everPublished ? new Set(flatten(d).map((q) => q.qid)) : new Set();
    saveState = 'saved';
    saveMessage = '';
    serverErrors = [];
    render();
    if (preview) preview.update(doc);
  }

  // ---- template chooser (/builder?new)

  async function chooser() {
    const t = await api('GET', '/api/surveys/templates');
    const title = el('input', { type: 'text', id: 'new-title', maxlength: 255, placeholder: 'Survey title', 'aria-label': 'Survey title' });
    const create = async (template) => {
      const r = await api('POST', '/api/surveys', { title: title.value || undefined, template: template || undefined });
      if (r.ok) navigate(`/builder?id=${r.data.id}`);
      else root.querySelector('.field-error').textContent = (r.data && (r.data.message || (r.data.errors && r.data.errors[0].message))) || 'Could not create the survey';
    };
    root.replaceChildren(
      el('div', { class: 'topbar' }, el('nav', null, el('a', { href: '/' }, '← Surveys'))),
      el('div', { class: 'layout' }, el('div', { class: 'chooser' },
        el('h1', null, 'New survey'),
        el('label', { for: 'new-title' }, 'Title'), title,
        el('div', { class: 'field-error', role: 'alert' }),
        el('h2', null, 'Start from'),
        el('button', { type: 'button', class: 'tpl', 'data-template': 'blank', onclick: () => create(null) }, el('strong', null, 'Blank survey'), 'Add your own questions.'),
        (t.data || []).map((x) => el('button', { type: 'button', class: 'tpl', 'data-template': x.name, onclick: () => create(x.name) },
          el('strong', null, x.title), `${x.questions} questions`)))));
  }

  // ---- start

  const ready = (async () => {
    if (params.has('new') && !params.get('id')) return chooser();
    const id = params.get('id');
    if (!id) { navigate('/builder?new'); return null; }
    const r = await api('GET', `/api/surveys/${encodeURIComponent(id)}`);
    if (!r.ok) {
      root.replaceChildren(el('div', { class: 'layout' }, el('div', { class: 'banner' }, r.status === 404 ? 'Survey not found.' : `Could not load the survey (HTTP ${r.status}).`, ' ', el('a', { href: '/' }, 'Back to surveys'))));
      return null;
    }
    load(r.data);
    return null;
  })();

  globalThis.addEventListener?.('beforeunload', (e) => { if (doc && (saveState === 'dirty' || saveState === 'invalid')) { e.preventDefault(); e.returnValue = ''; } });

  return { ready, doc: () => doc, flush: save, emptyDoc };
}

const auto = typeof document !== 'undefined' && document.getElementById('builder');
if (auto && auto.hasAttribute('data-autostart')) mountBuilder(auto);
