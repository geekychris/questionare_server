import { describe, it, expect } from 'vitest';
import { reduce, validate, toApi, emptyDoc, flatten, locate, slug, TYPES, earlierQuestions } from '/builder/assets/builderState.js';

const apply = (doc, ...actions) => actions.reduce((d, a) => reduce(d, a), doc);
const add = (doc, qtype, si = 0) => reduce(doc, { type: 'addQuestion', si, qtype });
const qids = (doc) => flatten(doc).map((q) => q.qid);

function withTexts(...texts) {
  let d = emptyDoc('Survey');
  texts.forEach((t) => { d = add(d, 'SHORT_TEXT'); d = reduce(d, { type: 'setText', qid: flatten(d).at(-1).qid, text: t }); });
  return d;
}

describe('builder state', () => {
  it('adds a question of each type with sensible defaults', () => {
    let d = emptyDoc('S');
    for (const t of TYPES) d = add(d, t.type);
    const qs = flatten(d);
    expect(qs).toHaveLength(9);
    const by = Object.fromEntries(qs.map((q) => [q.type, q]));
    expect(by.SINGLE_CHOICE.options.length).toBeGreaterThanOrEqual(2);
    expect(by.MULTIPLE_CHOICE.options.length).toBeGreaterThanOrEqual(2);
    expect(by.OTHER.options.some((o) => o.allowOther)).toBe(true);
    expect(by.RATING.config).toEqual({ max: 5 });
    expect(by.NPS.options).toEqual([]);
    expect(by.YES_NO.options).toEqual([]);
    expect(by.DATE.required).toBe(false);
    expect(new Set(qs.map((q) => q.qid)).size).toBe(9);
  });

  it('does not change the document it is given', () => {
    const d = emptyDoc('S');
    const before = JSON.stringify(d);
    add(d, 'SHORT_TEXT');
    expect(JSON.stringify(d)).toBe(before);
  });

  it('edits text and the required flag', () => {
    let d = add(emptyDoc('S'), 'SHORT_TEXT');
    const id = flatten(d)[0].qid;
    d = apply(d, { type: 'setText', qid: id, text: 'Your name' }, { type: 'setRequired', qid: id, required: true });
    expect(flatten(d)[0]).toMatchObject({ text: 'Your name', required: true });
  });

  it('generates the machine name once and keeps it when the text changes', () => {
    let d = add(emptyDoc('S'), 'SHORT_TEXT');
    const id = flatten(d)[0].qid;
    expect(flatten(d)[0].machineName).toBeNull();
    d = reduce(d, { type: 'setText', qid: id, text: "What's your favourite colour?" });
    expect(flatten(d)[0].machineName).toBe('whats_your_favourite_colour');
    d = reduce(d, { type: 'setText', qid: id, text: 'Pick a colour' });
    expect(flatten(d)[0].machineName).toBe('whats_your_favourite_colour');
  });

  it('gives duplicate wording a numeric suffix', () => {
    const d = withTexts('Comments', 'Comments', 'Comments');
    expect(flatten(d).map((q) => q.machineName)).toEqual(['comments', 'comments_2', 'comments_3']);
  });

  it('slugs like the server', () => {
    expect(slug('Café résumé')).toBe('cafe_resume');
    expect(slug('😀', 4)).toBe('question_4');
    expect(slug('2024 plans')).toBe('q_2024_plans');
    expect(slug('Submission ID')).toBe('q_submission_id');
    expect(slug('x'.repeat(60))).toHaveLength(40);
  });

  it('adds, edits and removes options (codes are fixed once the text is first typed)', () => {
    let d = add(emptyDoc('S'), 'SINGLE_CHOICE');
    const id = flatten(d)[0].qid;
    d = apply(d, { type: 'addOption', qid: id }, { type: 'setOptionText', qid: id, oi: 2, text: 'Third choice' });
    let q = flatten(d)[0];
    expect(q.options).toHaveLength(3);
    expect(q.options[2]).toMatchObject({ text: 'Third choice', value: 'third_choice' });
    d = reduce(d, { type: 'setOptionText', qid: id, oi: 2, text: 'Reworded' });
    expect(flatten(d)[0].options[2].value).toBe('third_choice');
    d = reduce(d, { type: 'removeOption', qid: id, oi: 0 });
    expect(flatten(d)[0].options).toHaveLength(2);
    expect(validate(reduce(d, { type: 'removeOption', qid: id, oi: 0 })).some((e) => e.path.endsWith('.options'))).toBe(true);
  });

  it('keeps the other option last when adding options', () => {
    let d = add(emptyDoc('S'), 'OTHER');
    const id = flatten(d)[0].qid;
    d = reduce(d, { type: 'addOption', qid: id });
    const o = flatten(d)[0].options;
    expect(o.at(-1).allowOther).toBe(true);
    expect(o).toHaveLength(3);
  });

  it('moves up and down and by drag and drop, keeping qids and machine names', () => {
    let d = withTexts('First', 'Second', 'Third');
    const [a, b, c] = qids(d);
    const names = Object.fromEntries(flatten(d).map((q) => [q.qid, q.machineName]));
    d = reduce(d, { type: 'moveDown', qid: a });
    expect(qids(d)).toEqual([b, a, c]);
    d = reduce(d, { type: 'moveUp', qid: c });
    expect(qids(d)).toEqual([b, c, a]);
    d = reduce(d, { type: 'moveUp', qid: b }); // already first: no change
    expect(qids(d)).toEqual([b, c, a]);
    d = reduce(d, { type: 'moveQuestion', from: { si: 0, qi: 2 }, to: { si: 0, qi: 0 } });
    expect(qids(d)).toEqual([a, b, c]);
    flatten(d).forEach((q) => expect(q.machineName).toBe(names[q.qid]));
  });

  it('adds sections, moves questions between them and moves sections', () => {
    let d = withTexts('One', 'Two');
    d = reduce(d, { type: 'addSection' });
    const [a, b] = qids(d);
    d = reduce(d, { type: 'moveQuestion', from: { si: 0, qi: 1 }, to: { si: 1, qi: 0 } });
    expect(d.sections.map((s) => s.questions.map((q) => q.qid))).toEqual([[a], [b]]);
    d = reduce(d, { type: 'moveDown', qid: a }); // crosses into the next section
    expect(d.sections.map((s) => s.questions.map((q) => q.qid))).toEqual([[], [a, b]]);
    d = reduce(d, { type: 'moveSection', from: 1, to: 0 });
    expect(d.sections[0].questions).toHaveLength(2);
    d = reduce(d, { type: 'setSectionTitle', si: 0, title: 'Page one' });
    expect(d.sections[0].title).toBe('Page one');
    d = reduce(d, { type: 'removeSection', si: 1 });
    expect(d.sections).toHaveLength(1);
    expect(reduce(d, { type: 'removeSection', si: 0 }).sections).toHaveLength(1); // the last one stays
  });

  describe('show-if', () => {
    const setup = () => {
      let d = emptyDoc('S');
      d = add(d, 'YES_NO'); d = add(d, 'SHORT_TEXT'); d = add(d, 'SHORT_TEXT');
      const [a, b, c] = qids(d);
      d = reduce(d, { type: 'setShowIf', qid: c, rule: { qid: a, op: 'eq', value: 'yes' } });
      return { d, a, b, c };
    };

    it('can only target earlier questions', () => {
      const { d, a, b } = setup();
      expect(earlierQuestions(d, qids(d)[2]).map((q) => q.qid)).toEqual([a, b]);
      expect(earlierQuestions(d, a)).toEqual([]);
      const bad = reduce(d, { type: 'setShowIf', qid: a, rule: { qid: qids(d)[2], op: 'answered' } });
      expect(validate(bad).some((e) => e.path.endsWith('.showIf'))).toBe(true);
      expect(validate(d).some((e) => e.path.endsWith('.showIf'))).toBe(false);
    });

    it('is cleared when the target is deleted', () => {
      const { d, a, c } = setup();
      const out = reduce(d, { type: 'removeQuestion', qid: a });
      expect(flatten(out).find((q) => q.qid === c).showIf).toBeNull();
    });

    it('is cleared when the target is moved after the dependant', () => {
      const { d, a, c } = setup();
      const out = reduce(d, { type: 'moveQuestion', from: { si: 0, qi: 0 }, to: { si: 0, qi: 2 } });
      expect(qids(out)[2]).toBe(a);
      expect(flatten(out).find((q) => q.qid === c).showIf).toBeNull();
    });

    it('is kept when something unrelated moves', () => {
      const { d, b, c } = setup();
      const out = reduce(d, { type: 'moveUp', qid: c });
      expect(qids(out)[1]).toBe(c);
      expect(flatten(out).find((q) => q.qid === c).showIf).not.toBeNull();
      expect(qids(out)).toContain(b);
    });

    it('is dropped when the target changes type', () => {
      const { d, a, c } = setup();
      const out = reduce(d, { type: 'setType', qid: a, qtype: 'SHORT_TEXT' });
      expect(flatten(out).find((q) => q.qid === c).showIf).toBeNull();
    });
  });

  it('changes type: choice options appear and go', () => {
    let d = add(emptyDoc('S'), 'SHORT_TEXT');
    const id = flatten(d)[0].qid;
    d = reduce(d, { type: 'setType', qid: id, qtype: 'SINGLE_CHOICE' });
    expect(flatten(d)[0].options.length).toBeGreaterThanOrEqual(2);
    d = reduce(d, { type: 'setType', qid: id, qtype: 'OTHER' });
    expect(flatten(d)[0].options.some((o) => o.allowOther)).toBe(true);
    d = reduce(d, { type: 'setType', qid: id, qtype: 'RATING' });
    expect(flatten(d)[0]).toMatchObject({ options: [], config: { max: 5 } });
    d = reduce(d, { type: 'setConfig', qid: id, config: { max: 10 } });
    expect(flatten(d)[0].config.max).toBe(10);
  });

  it('validates the way the server does', () => {
    let d = emptyDoc('');
    expect(validate(d).map((e) => e.path)).toEqual(['title']);
    d = add(reduce(d, { type: 'setTitle', title: 'T' }), 'SINGLE_CHOICE');
    expect(validate(d).map((e) => e.path)).toContain('sections[0].questions[0].text');
    const id = flatten(d)[0].qid;
    d = reduce(d, { type: 'setText', qid: id, text: 'Pick' });
    expect(validate(d)).toEqual([]);
    d = reduce(d, { type: 'setMachineName', qid: id, name: 'dup' });
    d = add(d, 'SHORT_TEXT');
    d = reduce(d, { type: 'setText', qid: flatten(d)[1].qid, text: 'Other' });
    d = reduce(d, { type: 'setMachineName', qid: flatten(d)[1].qid, name: 'dup' });
    expect(validate(d).map((e) => e.message)).toContain('Machine name already used.');
  });

  it('serialises to what the API takes and back without loss', () => {
    // a document as GET /api/surveys/{id} returns it
    const api = {
      id: 7, key: 'k', versionId: 3, versionNo: 1, status: 'DRAFT', editable: true, everPublished: false,
      title: 'T', intro: 'I',
      sections: [{ id: 1, title: 'Page', questions: [
        { qid: 'a', machineName: 'pick', type: 'SINGLE_CHOICE', text: 'Pick', required: true, showIf: null, config: null,
          options: [{ value: 'x', text: 'X' }, { value: 'y', text: 'Y' }] },
        { qid: 'b', machineName: 'why', type: 'SHORT_TEXT', text: 'Why', required: false, showIf: { qid: 'a', op: 'eq', value: 'x' }, config: null, options: [] },
      ] }],
    };
    expect(toApi(JSON.parse(JSON.stringify(api)))).toEqual(api);
    const edited = reduce(api, { type: 'setText', qid: 'b', text: 'Why?' });
    expect(toApi(edited).sections[0].questions[1]).toMatchObject({ qid: 'b', machineName: 'why', text: 'Why?' });
    expect(locate(edited, 'b')).toEqual({ si: 0, qi: 1 });
  });
});
