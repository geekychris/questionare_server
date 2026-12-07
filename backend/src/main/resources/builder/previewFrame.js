// Runs inside the preview iframe: renders whatever form the builder posts, with the respondent renderer.
import { renderSurvey } from '/r/assets/render.js';

const app = document.getElementById('app');
let last = null;

window.addEventListener('message', (ev) => {
  if (ev.origin !== location.origin || !ev.data || ev.data.type !== 'survey-preview') return;
  const form = ev.data.form;
  if (JSON.stringify(form) === last) return;
  last = JSON.stringify(form);
  renderSurvey(app, form, {
    onSubmit: () => Promise.resolve({ ok: true, message: 'This is a preview: nothing was sent.' }),
  });
});
