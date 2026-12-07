import { describe, it, expect, beforeEach } from 'vitest';
import { renderSurvey } from '/r/assets/render.js';
import { toForm } from '/builder/assets/preview.js';

let root;
beforeEach(() => { document.body.innerHTML = '<main id="app"></main>'; root = document.getElementById('app'); });

const q = (qid, type, text, extra = {}) => ({ qid, id: qid.length, type, text, required: false, showIf: null, config: null, ...extra });
const opts = (...vs) => vs.map((v) => ({ value: v, text: v.toUpperCase(), id: 1 }));

function click(el) { el.dispatchEvent(new MouseEvent('click', { bubbles: true })); }
function pick(name, value) {
  const input = root.querySelector(`input[name="${name}"][value="${value}"]`);
  input.checked = true;
  input.dispatchEvent(new Event('change', { bubbles: true }));
}
const visibleTexts = () => [...root.querySelectorAll('fieldset.question:not([hidden]) legend')].map((l) => l.textContent.replace(' *', ''));

describe('renderSurvey', () => {
  it('shows pages with Next, Back and Submit and blocks Next on a missing required answer', () => {
    renderSurvey(root, {
      title: 'T', description: 'D',
      sections: [
        { title: 'One', questions: [q('a', 'SHORT_TEXT', 'Name', { required: true })] },
        { title: 'Two', questions: [q('b', 'LONG_TEXT', 'More')] },
      ],
    });
    expect(root.querySelector('h1').textContent).toBe('T');
    expect(root.querySelector('.description').textContent).toBe('D');
    const next = root.querySelector('[data-act=next]');
    const back = root.querySelector('[data-act=back]');
    const submit = root.querySelector('[data-act=submit]');
    expect(root.querySelector('.progress').textContent).toBe('Page 1 of 2');
    expect(next.hidden).toBe(false);
    expect(back.hidden).toBe(true);
    expect(submit.hidden).toBe(true);
    expect(root.querySelector('section[data-page="1"]').hidden).toBe(true);

    click(next);
    const err = root.querySelector('[data-qid=a] .error');
    expect(err.hidden).toBe(false);
    expect(err.textContent).toMatch(/required/);
    expect(root.querySelector('section[data-page="0"]').hidden).toBe(false);

    const input = root.querySelector('[data-qid=a] input');
    input.value = 'Ann';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    click(next);
    expect(root.querySelector('section[data-page="1"]').hidden).toBe(false);
    expect(root.querySelector('.progress').textContent).toBe('Page 2 of 2');
    expect(next.hidden).toBe(true);
    expect(submit.hidden).toBe(false);
    expect(back.hidden).toBe(false);
    click(back);
    expect(root.querySelector('section[data-page="0"]').hidden).toBe(false);
  });

  it('reveals and hides Q3 live when Q2 changes', () => {
    renderSurvey(root, {
      title: 'T',
      sections: [{ questions: [
        q('q2', 'YES_NO', 'Happy?'),
        q('q3', 'SHORT_TEXT', 'Why not?', { showIf: { qid: 'q2', op: 'eq', value: 'no' } }),
      ] }],
    });
    expect(visibleTexts()).toEqual(['1. Happy?']);
    pick(root.querySelector('[data-qid=q2] input').name, 'no');
    expect(visibleTexts()).toEqual(['1. Happy?', '2. Why not?']);
    pick(root.querySelector('[data-qid=q2] input').name, 'yes');
    expect(visibleTexts()).toEqual(['1. Happy?']);
  });

  it('a required question that is hidden does not block submitting', async () => {
    let sent = null;
    renderSurvey(root, {
      title: 'T',
      sections: [{ questions: [
        q('q2', 'YES_NO', 'Happy?', { required: true }),
        q('q3', 'SHORT_TEXT', 'Why not?', { required: true, showIf: { qid: 'q2', op: 'eq', value: 'no' } }),
      ] }],
    }, { onSubmit: async (a) => { sent = a; return { ok: true }; } });
    pick(root.querySelector('[data-qid=q2] input').name, 'yes');
    root.querySelector('form').dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    await Promise.resolve();
    expect(sent).toEqual([{ qid: 'q2', questionId: 2, value: 'yes' }]);
  });

  it('renders rating 1-5 and 1-10 and NPS 0-10 as buttons', () => {
    renderSurvey(root, {
      title: 'T',
      sections: [{ questions: [
        q('r5', 'RATING', 'R5', { config: { max: 5 } }),
        q('r10', 'RATING', 'R10', { config: { max: 10 } }),
        q('n', 'NPS', 'NPS'),
      ] }],
    });
    const values = (qid) => [...root.querySelectorAll(`[data-qid=${qid}] .scale-btn input`)].map((i) => i.value);
    expect(values('r5')).toEqual(['1', '2', '3', '4', '5']);
    expect(values('r10')).toHaveLength(10);
    expect(values('r10')[9]).toBe('10');
    expect(values('n')).toEqual(['0', '1', '2', '3', '4', '5', '6', '7', '8', '9', '10']);
  });

  it('renders a date input, text inputs and choice controls', () => {
    renderSurvey(root, {
      title: 'T',
      sections: [{ questions: [
        q('d', 'DATE', 'When'),
        q('s', 'SHORT_TEXT', 'Short'),
        q('l', 'LONG_TEXT', 'Long'),
        q('c', 'SINGLE_CHOICE', 'One', { options: opts('a', 'b') }),
        q('m', 'MULTIPLE_CHOICE', 'Many', { options: opts('x', 'y', 'z') }),
      ] }],
    });
    expect(root.querySelector('[data-qid=d] input').type).toBe('date');
    expect(root.querySelector('[data-qid=s] input').type).toBe('text');
    expect(root.querySelector('[data-qid=l] textarea')).not.toBeNull();
    expect(root.querySelectorAll('[data-qid=c] input[type=radio]')).toHaveLength(2);
    expect(root.querySelectorAll('[data-qid=m] input[type=checkbox]')).toHaveLength(3);
  });

  it('other (please specify) reveals a text box and requires text', async () => {
    let sent = null;
    renderSurvey(root, {
      title: 'T',
      sections: [{ questions: [q('o', 'OTHER', 'How', { options: [{ value: 'a', text: 'A', id: 1 }, { value: 'other', text: 'Other', id: 2, allowOther: true }] })] }],
    }, { onSubmit: async (a) => { sent = a; return { ok: true }; } });
    const other = root.querySelector('input.other');
    expect(other.hidden).toBe(true);
    const name = root.querySelector('[data-qid=o] input[type=radio]').name;
    pick(name, 'other');
    expect(other.hidden).toBe(false);
    root.querySelector('form').dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    expect(root.querySelector('[data-qid=o] .error').textContent).toMatch(/specify/);
    expect(sent).toBeNull();
    pick(name, 'a');
    expect(other.hidden).toBe(true);
    pick(name, 'other');
    expect(other.hidden).toBe(false);
    other.value = 'Green';
    root.querySelector('form').dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    await Promise.resolve();
    expect(sent).toEqual([{ qid: 'o', questionId: 1, optionId: 2, otherText: 'Green' }]);
  });

  it('collects answers in the submission shape', async () => {
    let sent = null;
    renderSurvey(root, {
      title: 'T',
      sections: [{ questions: [
        { ...q('m', 'MULTIPLE_CHOICE', 'Many', { options: [{ value: 'x', text: 'X', id: 11 }, { value: 'y', text: 'Y', id: 12 }] }), id: 5 },
        { ...q('r', 'RATING', 'Rate', { config: { max: 5 } }), id: 6 },
        { ...q('t', 'LONG_TEXT', 'Say'), id: 7 },
      ] }],
    }, { onSubmit: async (a) => { sent = a; return { ok: true, message: 'Thanks' }; } });
    const m = root.querySelectorAll('[data-qid=m] input');
    m[0].checked = true; m[1].checked = true;
    m[0].dispatchEvent(new Event('change', { bubbles: true }));
    pick(root.querySelector('[data-qid=r] input').name, '4');
    const ta = root.querySelector('[data-qid=t] textarea');
    ta.value = ' hello ';
    ta.dispatchEvent(new Event('input', { bubbles: true }));
    root.querySelector('form').dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    await new Promise((r) => setTimeout(r, 0));
    expect(sent).toEqual([
      { qid: 'm', questionId: 5, optionIds: [11, 12] },
      { qid: 'r', questionId: 6, value: '4' },
      { qid: 't', questionId: 7, text: 'hello' },
    ]);
    expect(root.textContent).toContain('Thanks');
  });

  it('the builder preview and the respondent page render the same DOM for the same survey', () => {
    // the builder's document ...
    const doc = {
      title: 'Same', intro: 'Hello',
      sections: [
        { title: 'A', questions: [
          { qid: 'a', type: 'SINGLE_CHOICE', text: 'Pick', required: true, showIf: null, config: null, options: [{ value: 'x', text: 'X' }, { value: 'y', text: 'Y' }] },
          { qid: 'b', type: 'SHORT_TEXT', text: 'Why', required: false, showIf: { qid: 'a', op: 'eq', value: 'x' }, config: null, options: [] },
        ] },
        { title: null, questions: [{ qid: 'c', type: 'RATING', text: 'Rate', required: false, showIf: null, config: { max: 10 }, options: [] }] },
      ],
    };
    // ... and what GET /r/<token>/form returns for it (database ids added, absent members dropped)
    const served = {
      title: 'Same', description: 'Hello', requireLogin: false,
      sections: [
        { title: 'A', questions: [
          { id: 11, qid: 'a', text: 'Pick', type: 'SINGLE_CHOICE', required: true, options: [{ id: 1, value: 'x', text: 'X' }, { id: 2, value: 'y', text: 'Y' }] },
          { id: 12, qid: 'b', text: 'Why', type: 'SHORT_TEXT', required: false, showIf: { qid: 'a', op: 'eq', value: 'x' } },
        ] },
        { title: null, questions: [{ id: 13, qid: 'c', text: 'Rate', type: 'RATING', required: false, config: { max: 10 } }] },
      ],
    };
    const a = document.createElement('div');
    const b = document.createElement('div');
    document.body.append(a, b);
    renderSurvey(a, toForm(doc));
    renderSurvey(b, served);
    // control names are per-render counters, so they match too
    expect(a.innerHTML).toEqual(b.innerHTML);
    expect(a.innerHTML).toContain('Pick');
  });
});
