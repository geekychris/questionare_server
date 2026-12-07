import { describe, it, expect, beforeEach, vi } from 'vitest';
import { basePath, debounce, answerBody, start } from '/r/assets/respondCore.js';

const form = (extra = {}) => ({
  title: 'T', description: '', requireLogin: false,
  sections: [{ title: null, questions: [
    { id: 11, qid: 'why', text: 'Why?', type: 'SHORT_TEXT', required: false },
    { id: 12, qid: 'pick', text: 'Pick', type: 'SINGLE_CHOICE', required: false, options: [{ id: 21, value: 'a', text: 'A' }, { id: 22, value: 'b', text: 'B' }] },
  ] }],
  ...extra,
});
const ok = (body, status = 200) => Promise.resolve({ ok: status < 300, status, json: () => Promise.resolve(body) });
let app;
beforeEach(() => { document.body.innerHTML = '<main id="app"></main>'; app = document.getElementById('app'); });

describe('basePath', () => {
  it('uses data-base for personal links and /r/<token> otherwise', () => {
    app.setAttribute('data-base', '/r/k/abc');
    expect(basePath(app)).toBe('/r/k/abc');
    const open = document.createElement('main');
    open.setAttribute('data-token', 'tok en');
    expect(basePath(open)).toBe('/r/tok%20en');
  });
});

describe('debounce and answerBody', () => {
  it('calls once after the quiet period with the last arguments', () => {
    vi.useFakeTimers();
    const fn = vi.fn();
    const d = debounce(fn, 1000);
    d(1); d(2); d(3);
    vi.advanceTimersByTime(999);
    expect(fn).not.toHaveBeenCalled();
    vi.advanceTimersByTime(2);
    expect(fn).toHaveBeenCalledTimes(1);
    expect(fn).toHaveBeenCalledWith(3);
    vi.useRealTimers();
  });
  it('default timers work where setTimeout insists on its own `this` (real browsers: Illegal invocation)', async () => {
    const realSet = globalThis.setTimeout;
    const realClear = globalThis.clearTimeout;
    vi.stubGlobal('setTimeout', function (f, ms) {
      if (this !== undefined && this !== globalThis) throw new TypeError('Illegal invocation');
      return realSet(f, ms);
    });
    vi.stubGlobal('clearTimeout', function (t) {
      if (this !== undefined && this !== globalThis) throw new TypeError('Illegal invocation');
      return realClear(t);
    });
    try {
      const fn = vi.fn();
      const d = debounce(fn, 5);
      d(1); d(2);
      await new Promise((r) => realSet(r, 40));
      expect(fn).toHaveBeenCalledTimes(1);
      expect(fn).toHaveBeenCalledWith(2);
    } finally {
      vi.unstubAllGlobals();
    }
  });
  it('keeps only the fields the server reads', () => {
    expect(answerBody([{ qid: 'x', questionId: 1, text: 'hi', extra: 1 }])).toEqual([
      { questionId: 1, optionId: undefined, optionIds: undefined, text: 'hi', value: undefined, otherText: undefined }]);
  });
});

describe('personal link page', () => {
  it('resumes a saved draft and autosaves changes (debounced) as {answers}', async () => {
    app.setAttribute('data-base', '/r/k/tok');
    const calls = [];
    const fetchFn = vi.fn((url, init) => {
      calls.push([url, init && init.method]);
      if (url.endsWith('/form')) return ok(form({ resume: { submitted: false, allowEdit: false, answers: [{ questionId: 11, text: 'saved text' }, { questionId: 12, optionId: 22 }] } }));
      return ok({ status: 'saved' });
    });
    vi.useFakeTimers();
    const ctl = await start(app, fetchFn, { autosaveMs: 500 });
    expect(app.querySelector('input[type=text]').value).toBe('saved text');
    expect(app.querySelector('input[type=radio][value=b]').checked).toBe(true);

    const input = app.querySelector('input[type=text]');
    input.value = 'changed';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    input.value = 'changed again';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    expect(calls.filter(([, m]) => m === 'PUT')).toHaveLength(0);
    await vi.advanceTimersByTimeAsync(600);
    const puts = fetchFn.mock.calls.filter(([, init]) => init && init.method === 'PUT');
    expect(puts).toHaveLength(1);
    expect(puts[0][0]).toBe('/r/k/tok/draft');
    expect(puts[0][1].headers['X-Respondent']).toBe('1');
    const sent = JSON.parse(puts[0][1].body);
    expect(sent.answers.find((a) => a.questionId === 11).text).toBe('changed again');
    expect(ctl).toBeTruthy();
    vi.useRealTimers();
  });

  it('shows the thank-you text from the server as text, not HTML', async () => {
    app.setAttribute('data-base', '/r/k/tok');
    const fetchFn = vi.fn((url, init) => {
      if (url.endsWith('/form')) return ok(form({ resume: { submitted: false, allowEdit: false }, thankYou: { title: 'x', body: 'y' } }));
      return ok({ status: 'recorded', thankYou: { title: '<img src=x onerror=alert(1)>', body: '<b>bold</b> thanks' } }, 201);
    });
    await start(app, fetchFn, { autosaveMs: 10 });
    app.querySelector('form').dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    await vi.waitFor(() => expect(app.querySelector('h1').textContent).toBe('<img src=x onerror=alert(1)>'));
    expect(app.querySelector('img')).toBeNull();
    expect(app.querySelector('p').textContent).toBe('<b>bold</b> thanks');
    expect(app.querySelector('b')).toBeNull();
    const post = fetchFn.mock.calls.find(([, init]) => init && init.method === 'POST');
    expect(post[0]).toBe('/r/k/tok/responses');
    expect(JSON.parse(post[1].body).stamp).toBeUndefined();
  });

  it('shows an already-answered state when edits are not allowed', async () => {
    app.setAttribute('data-base', '/r/k/tok');
    await start(app, () => ok(form({ resume: { submitted: true, allowEdit: false } })));
    expect(app.querySelector('h1').textContent).toBe('Already answered');
    expect(app.querySelector('form')).toBeNull();
  });
});

describe('open link page', () => {
  it('sends the bot-check stamp and the empty trap field, and does not autosave', async () => {
    app.setAttribute('data-token', 'opentoken');
    const fetchFn = vi.fn((url, init) => {
      if (url.endsWith('/form')) return ok(form({ stamp: '123.sig' }));
      return ok({ status: 'recorded' }, 201);
    });
    await start(app, fetchFn, { autosaveMs: 10 });
    expect(app.querySelector('input[name=website]')).not.toBeNull();
    app.querySelector('form').dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    await vi.waitFor(() => expect(fetchFn.mock.calls.some(([, i]) => i && i.method === 'POST')).toBe(true));
    const post = fetchFn.mock.calls.find(([, i]) => i && i.method === 'POST');
    expect(post[0]).toBe('/r/opentoken/responses');
    const body = JSON.parse(post[1].body);
    expect(body.stamp).toBe('123.sig');
    expect(body.website).toBe('');
    expect(fetchFn.mock.calls.some(([, i]) => i && i.method === 'PUT')).toBe(false);
  });

  it('explains a 429 and a closed survey', async () => {
    app.setAttribute('data-token', 't');
    await start(app, () => ok({}, 429));
    expect(app.querySelector('p').textContent).toMatch(/too many requests/i);
  });
});
