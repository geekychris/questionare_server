import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { mountBuilder } from '/builder/assets/builder.js';

function apiDoc(extra = {}) {
  return {
    id: 7, key: 'lunch', versionId: 1, versionNo: 1, status: 'DRAFT', editable: true, everPublished: false,
    title: 'Lunch', intro: 'Hello',
    sections: [{ id: 1, title: '', questions: [
      { qid: 'a', machineName: 'first_q', type: 'SHORT_TEXT', text: 'First', required: false, showIf: null, config: null, options: [] },
      { qid: 'b', machineName: 'second_q', type: 'SHORT_TEXT', text: 'Second', required: false, showIf: null, config: null, options: [] },
      { qid: 'c', machineName: 'third_q', type: 'SHORT_TEXT', text: 'Third', required: false, showIf: null, config: null, options: [] },
    ] }],
    ...extra,
  };
}

/** A fetch that records calls and answers from `routes` ("GET /url" → data or {status, data}). */
function fakeFetch(routes) {
  const calls = [];
  const f = async (url, init = {}) => {
    const method = init.method || 'GET';
    const call = { url, method, headers: init.headers || {}, body: init.body ? JSON.parse(init.body) : undefined };
    calls.push(call);
    let r = routes[`${method} ${url}`];
    if (typeof r === 'function') r = r(call);
    if (r === undefined) r = { status: 404, data: {} };
    const wrapped = r && typeof r.status === 'number' && 'data' in r ? r : { status: 200, data: r };
    return { ok: wrapped.status < 300, status: wrapped.status, json: async () => wrapped.data };
  };
  f.calls = calls;
  return f;
}

const csrf = { headerName: 'X-CSRF-TOKEN', token: 'tok-1' };
let root;
beforeEach(() => { document.body.innerHTML = '<div id="builder"></div>'; root = document.getElementById('builder'); });
afterEach(() => { vi.useRealTimers(); });

const preview = () => ({ update: vi.fn() });
const texts = () => [...root.querySelectorAll('.q-card .qtext')].map((i) => i.value);
const tick = () => new Promise((r) => setTimeout(r, 0));
const typeInto = (input, value) => { input.value = value; input.dispatchEvent(new Event('input', { bubbles: true })); };

async function open(routes = {}, deps = {}) {
  const fetch = fakeFetch({ 'GET /api/surveys/7': apiDoc(), 'GET /api/csrf': csrf, ...routes });
  const b = mountBuilder(root, { fetch, search: '?id=7', debounceMs: 50, preview: preview(), ...deps });
  await b.ready;
  return { b, fetch };
}

describe('builder page', () => {
  it('renders the title, intro and the question list', async () => {
    await open();
    expect(root.querySelector('#sv-title').value).toBe('Lunch');
    expect(root.querySelector('#sv-intro').value).toBe('Hello');
    expect(texts()).toEqual(['First', 'Second', 'Third']);
    expect(root.querySelector('.badge').textContent).toContain('Draft');
    expect(root.querySelector('.chip').value).toBe('first_q');
    expect(root.querySelector('.phone')).not.toBeNull(); // the 390px preview frame
  });

  it('clicking Add question inserts an inline editor of the chosen type', async () => {
    await open();
    root.querySelector('.add-row select').value = 'RATING';
    root.querySelector('[data-act=add-question]').click();
    const cards = root.querySelectorAll('.q-card');
    expect(cards).toHaveLength(4);
    expect(cards[3].querySelector('select[aria-label="Rating scale"]')).not.toBeNull();
    expect(cards[3].querySelector('.qtext').value).toBe('');
  });

  it('the Move down button reorders the DOM', async () => {
    await open();
    root.querySelectorAll('.q-card')[0].querySelector('[data-act=down]').click();
    expect(texts()).toEqual(['Second', 'First', 'Third']);
    root.querySelectorAll('.q-card')[2].querySelector('[data-act=up]').click();
    expect(texts()).toEqual(['Second', 'Third', 'First']);
  });

  it('drag and drop reorders (dragstart, dragover, drop)', async () => {
    await open();
    const list = root.querySelector('.q-list');
    const first = root.querySelectorAll('.q-card')[0];
    first.querySelector('.handle').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
    expect(first.draggable).toBe(true);
    first.dispatchEvent(new Event('dragstart', { bubbles: true }));
    expect(first.classList.contains('dragging')).toBe(true);
    const over = new MouseEvent('dragover', { bubbles: true, cancelable: true, clientY: 1000 });
    list.dispatchEvent(over);
    expect(over.defaultPrevented).toBe(true);
    list.dispatchEvent(new MouseEvent('drop', { bubbles: true, cancelable: true, clientY: 1000 })); // below everything
    expect(texts()).toEqual(['Second', 'Third', 'First']);
  });

  it('a drag that does not start on the handle does not drag the card', async () => {
    await open();
    const first = root.querySelectorAll('.q-card')[0];
    first.querySelector('.qtext').dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
    expect(first.draggable).toBe(false);
  });

  it('shows validation errors inline and disables Publish until they are fixed', async () => {
    await open();
    const publish = root.querySelector('[data-act=publish]');
    expect(publish.disabled).toBe(false);
    typeInto(root.querySelectorAll('.qtext')[1], '');
    const slot = root.querySelector('[data-err-path="sections[0].questions[1].text"]');
    expect(slot.textContent).toBe('Write the question.');
    expect(publish.disabled).toBe(true);
    expect(root.querySelector('.errors').hidden).toBe(false);
    typeInto(root.querySelectorAll('.qtext')[1], 'Second again');
    expect(slot.textContent).toBe('');
    expect(publish.disabled).toBe(false);
  });

  it('autosaves once, debounced, with the CSRF header', async () => {
    vi.useFakeTimers();
    const put = vi.fn((call) => apiDoc({ title: call.body.title }));
    const fetch = fakeFetch({ 'GET /api/surveys/7': apiDoc(), 'GET /api/csrf': csrf, 'PUT /api/surveys/7/draft': put });
    const b = mountBuilder(root, { fetch, search: '?id=7', debounceMs: 800, preview: preview() });
    await vi.advanceTimersByTimeAsync(0);
    await b.ready;
    const title = root.querySelector('#sv-title');
    for (const v of ['L', 'Lu', 'Lun', 'Lunch 2']) typeInto(title, v);
    await vi.advanceTimersByTimeAsync(799);
    expect(put).not.toHaveBeenCalled();
    expect(root.querySelector('.savestate').textContent).toBe('Unsaved changes…');
    await vi.advanceTimersByTimeAsync(5);
    expect(put).toHaveBeenCalledTimes(1);
    const call = fetch.calls.find((c) => c.method === 'PUT');
    expect(call.headers['X-CSRF-TOKEN']).toBe('tok-1');
    expect(call.body.title).toBe('Lunch 2');
    expect(call.body.sections[0].questions).toHaveLength(3);
    await vi.advanceTimersByTimeAsync(2000);
    expect(put).toHaveBeenCalledTimes(1);
    expect(root.querySelector('.savestate').textContent).toBe('All changes saved');
  });

  it('does not send an invalid draft', async () => {
    vi.useFakeTimers();
    const put = vi.fn(() => apiDoc());
    const fetch = fakeFetch({ 'GET /api/surveys/7': apiDoc(), 'GET /api/csrf': csrf, 'PUT /api/surveys/7/draft': put });
    const b = mountBuilder(root, { fetch, search: '?id=7', debounceMs: 50, preview: preview() });
    await vi.advanceTimersByTimeAsync(0);
    await b.ready;
    typeInto(root.querySelector('#sv-title'), '');
    await vi.advanceTimersByTimeAsync(500);
    expect(put).not.toHaveBeenCalled();
    expect(root.querySelector('.savestate').textContent).toMatch(/Fix 1 problem/);
  });

  it('publishes: saves first, posts publish, then shows the published version read-only', async () => {
    const published = apiDoc({ status: 'PUBLISHED', editable: false, everPublished: true, latestPublishedVersion: 1 });
    const { fetch } = await open({
      'PUT /api/surveys/7/draft': apiDoc({ title: 'Lunch!' }),
      'POST /api/surveys/7/publish': published,
    });
    typeInto(root.querySelector('#sv-title'), 'Lunch!');
    root.querySelector('[data-act=publish]').click();
    await tick(); await tick(); await tick();
    const methods = fetch.calls.filter((c) => c.method !== 'GET' || c.url !== '/api/csrf').map((c) => `${c.method} ${c.url}`);
    expect(methods).toEqual(['GET /api/surveys/7', 'PUT /api/surveys/7/draft', 'POST /api/surveys/7/publish']);
    expect(root.querySelector('.badge').textContent).toContain('Published');
    expect(root.querySelector('.editor').classList.contains('readonly')).toBe(true);
    expect(root.querySelector('[data-act=new-version]')).not.toBeNull();
    expect(root.querySelector('[data-act=publish]')).toBeNull();
    expect(root.querySelector('.chip').tagName).toBe('CODE'); // machine names are fixed once published
  });

  it('a published survey cannot be edited; Edit as new version loads the next draft', async () => {
    const published = apiDoc({ status: 'PUBLISHED', editable: false, everPublished: true });
    const v2 = apiDoc({ versionNo: 2, everPublished: true, latestPublishedVersion: 1 });
    const { b, fetch } = await open({ 'GET /api/surveys/7': published, 'POST /api/surveys/7/versions': v2 });
    root.querySelectorAll('.q-card')[0].querySelector('[data-act=down]').click();
    expect(texts()).toEqual(['First', 'Second', 'Third']); // no change
    root.querySelector('[data-act=new-version]').click();
    await tick(); await tick();
    expect(root.querySelector('.badge').textContent).toContain('version 2');
    expect(root.querySelector('[data-act=publish]')).not.toBeNull();
    // names of questions that were published stay fixed in the new draft; new ones are editable
    expect(root.querySelector('.chip').tagName).toBe('CODE');
    root.querySelector('[data-act=add-question]').click();
    typeInto([...root.querySelectorAll('.qtext')].at(-1), 'Brand new');
    expect([...root.querySelectorAll('.q-card')].at(-1).querySelector('input.chip').value).toBe('brand_new');
    expect(b.doc().versionNo).toBe(2);
    expect(fetch.calls.some((c) => c.url === '/api/surveys/7/versions' && c.headers['X-CSRF-TOKEN'] === 'tok-1')).toBe(true);
  });

  it('shows what the server rejected next to the field', async () => {
    vi.useFakeTimers();
    const fetch = fakeFetch({
      'GET /api/surveys/7': apiDoc(), 'GET /api/csrf': csrf,
      'PUT /api/surveys/7/draft': { status: 400, data: { errors: [{ path: 'sections[0].questions[0].machineName', message: 'duplicate machine name first_q' }] } },
    });
    const b = mountBuilder(root, { fetch, search: '?id=7', debounceMs: 20, preview: preview() });
    await vi.advanceTimersByTimeAsync(0);
    await b.ready;
    typeInto(root.querySelector('#sv-intro'), 'changed');
    await vi.advanceTimersByTimeAsync(100);
    expect(root.querySelector('[data-err-path="sections[0].questions[0].machineName"]').textContent).toBe('duplicate machine name first_q');
    expect(root.querySelector('[data-act=publish]').disabled).toBe(true);
  });

  it('the show-if picker only offers earlier questions', async () => {
    await open();
    const cards = root.querySelectorAll('.q-card');
    expect(cards[0].querySelector('.showif')).toBeNull();
    const second = cards[1].querySelector('.showif select');
    expect([...second.options].map((o) => o.textContent)).toEqual(['always', 'only if Q1: First']);
    const third = cards[2].querySelector('.showif select');
    expect(third.options).toHaveLength(3);
  });

  it('the template chooser creates a survey from the chosen template and opens it', async () => {
    const navigate = vi.fn();
    const fetch = fakeFetch({
      'GET /api/surveys/templates': [{ name: 'event_feedback', title: 'Event feedback', questions: 6 }, { name: 'nps', title: 'Net Promoter Score', questions: 2 }],
      'GET /api/csrf': csrf,
      'POST /api/surveys': { status: 201, data: { id: 42 } },
    });
    const b = mountBuilder(root, { fetch, search: '?new', navigate, preview: preview() });
    await b.ready;
    expect([...root.querySelectorAll('[data-template]')].map((x) => x.dataset.template)).toEqual(['blank', 'event_feedback', 'nps']);
    root.querySelector('#new-title').value = 'My event';
    root.querySelector('[data-template=event_feedback]').click();
    await tick(); await tick();
    const post = fetch.calls.find((c) => c.method === 'POST');
    expect(post.body).toEqual({ title: 'My event', template: 'event_feedback' });
    expect(post.headers['X-CSRF-TOKEN']).toBe('tok-1');
    expect(navigate).toHaveBeenCalledWith('/builder?id=42');
  });

  it('duplicates into a new survey and opens it', async () => {
    const navigate = vi.fn();
    const { fetch } = await open({ 'POST /api/surveys/7/duplicate': { status: 201, data: { id: 9 } } }, { navigate });
    root.querySelector('[data-act=duplicate]').click();
    await tick(); await tick();
    expect(fetch.calls.some((c) => c.url === '/api/surveys/7/duplicate')).toBe(true);
    expect(navigate).toHaveBeenCalledWith('/builder?id=9');
  });

  it('reports a survey that is not there', async () => {
    const fetch = fakeFetch({ 'GET /api/surveys/7': { status: 404, data: {} } });
    const b = mountBuilder(root, { fetch, search: '?id=7', preview: preview() });
    await b.ready;
    expect(root.textContent).toContain('Survey not found');
  });
});
