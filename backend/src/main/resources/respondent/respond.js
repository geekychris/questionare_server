// Respondent page for /r/<token>: loads the survey from /r/<token>/form, renders it with the shared
// renderer (the builder preview uses the same one) and posts the answers to /r/<token>/responses.
import { renderSurvey } from '/r/assets/render.js';

const app = document.getElementById('app');
const token = app.getAttribute('data-token');
const base = '/r/' + encodeURIComponent(token);

function message(title, text) {
  app.textContent = '';
  const h = document.createElement('h1');
  h.textContent = title;
  const p = document.createElement('p');
  p.textContent = text;
  app.append(h, p);
}

function errorText(res, body) {
  if (res.status === 410) return 'This survey is closed and no longer accepts answers.';
  if (res.status === 404) return 'This survey link is not valid.';
  if (res.status === 409) return 'You have already answered this survey.';
  if (res.status === 401) return 'Please sign in to answer this survey.';
  return (body && body.message) || ('Something went wrong (HTTP ' + res.status + ').');
}

async function submit(answers) {
  const body = answers.map((a) => ({
    questionId: a.questionId, optionId: a.optionId, optionIds: a.optionIds,
    text: a.text, value: a.value, otherText: a.otherText,
  }));
  const res = await fetch(base + '/responses', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-Respondent': '1' },
    body: JSON.stringify({ answers: body }),
  });
  if (res.ok) return { ok: true };
  const err = await res.json().catch(() => null);
  return { ok: false, message: errorText(res, err) };
}

fetch(base + '/form', { credentials: 'same-origin', headers: { Accept: 'application/json' } })
  .then(async (res) => {
    if (res.ok) { renderSurvey(app, await res.json(), { onSubmit: submit }); return; }
    const body = await res.json().catch(() => null);
    message('Survey unavailable', errorText(res, body));
  })
  .catch(() => message('Survey unavailable', 'Network error, please reload.'));
