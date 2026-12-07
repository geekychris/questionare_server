// The respondent page's logic, apart from the DOM bootstrap (respond.js) so tests can drive it.
// Works for the anonymous open link (/r/<token>: bot-check stamp and trap field) and for a personal
// link (/r/k/<token>: saved draft, resume, edit until close).
import { renderSurvey } from './render.js';

/** Where this page's JSON endpoints live: data-base (personal link) or /r/<data-token>. */
export function basePath(app) {
  const base = app.getAttribute('data-base');
  if (base) return base;
  return '/r/' + encodeURIComponent(app.getAttribute('data-token'));
}

// Wrapped on purpose: `timers.setTimeout(...)` on an object holding the bare window.setTimeout throws
// "Illegal invocation" in a real browser (wrong `this`), which silently disabled autosave.
const realTimers = { setTimeout: (f, ms) => setTimeout(f, ms), clearTimeout: (t) => clearTimeout(t) };

export function debounce(fn, ms, timers = realTimers) {
  let t = null;
  return (...args) => {
    if (t !== null) timers.clearTimeout(t);
    t = timers.setTimeout(() => { t = null; fn(...args); }, ms);
  };
}

/** The answer fields the server reads (the renderer's qid is only for the page). */
export function answerBody(answers) {
  return answers.map((a) => ({
    questionId: a.questionId, optionId: a.optionId, optionIds: a.optionIds,
    text: a.text, value: a.value, otherText: a.otherText,
  }));
}

export function errorText(res, body) {
  if (res.status === 410) return 'This survey is closed and no longer accepts answers.';
  if (res.status === 404) return 'This survey link is not valid.';
  if (res.status === 409) return 'You have already answered this survey.';
  if (res.status === 401) return 'Please sign in to answer this survey.';
  if (res.status === 429) return 'Too many requests. Please wait a little and try again.';
  return (body && body.message) || ('Something went wrong (HTTP ' + res.status + ').');
}

function message(app, title, text) {
  app.textContent = '';
  const h = document.createElement('h1');
  h.textContent = title;
  const p = document.createElement('p');
  p.textContent = text;
  app.append(h, p);
}

/** Loads the form and runs the page. Server text (thank-you) is always inserted as text, never as HTML. */
export async function start(app, fetchFn, opts = {}) {
  const base = basePath(app);
  const delay = opts.autosaveMs === undefined ? 1500 : opts.autosaveMs;
  let res;
  try {
    res = await fetchFn(base + '/form', { credentials: 'same-origin', headers: { Accept: 'application/json' } });
  } catch (e) {
    message(app, 'Survey unavailable', 'Network error, please reload.');
    return;
  }
  if (!res.ok) {
    const body = await res.json().catch(() => null);
    message(app, 'Survey unavailable', errorText(res, body));
    return;
  }
  const form = await res.json();
  const personal = !!form.resume;
  const thank = form.thankYou || {};
  if (personal && form.resume.submitted && !form.resume.allowEdit) {
    message(app, 'Already answered', 'You have already answered this survey. Thank you!');
    return;
  }

  let ctl = null;
  const json = { 'Content-Type': 'application/json', 'X-Respondent': '1' };
  const saveDraft = async () => {
    if (!ctl) return;
    try {
      await fetchFn(base + '/draft', {
        method: 'PUT', credentials: 'same-origin', headers: json,
        body: JSON.stringify({ answers: answerBody(ctl.collectAnswers()) }),
      });
    } catch (e) { /* the next change saves again */ }
  };
  const autosave = personal ? debounce(saveDraft, delay, opts.timers) : null;

  async function submit(answers) {
    const payload = { answers: answerBody(answers) };
    if (!personal) {
      payload.stamp = form.stamp;
      payload.website = ctl ? ctl.honeypot() : '';
    }
    const r = await fetchFn(base + '/responses', { method: 'POST', credentials: 'same-origin', headers: json, body: JSON.stringify(payload) });
    if (r.ok) {
      const body = await r.json().catch(() => null);
      const t = (body && body.thankYou) || thank;
      return { ok: true, title: t.title, message: t.body };
    }
    const err = await r.json().catch(() => null);
    return { ok: false, message: errorText(r, err) };
  }

  ctl = renderSurvey(app, form, {
    onSubmit: submit,
    onChange: autosave || undefined,
    initial: personal && form.resume.answers ? form.resume.answers : undefined,
    honeypot: !personal,
  });
  return ctl;
}
