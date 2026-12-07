// The live preview: the survey document turned into the form the respondent page gets, shown in a
// 390px frame that runs the same renderer (/r/assets/render.js) as /r/<token>.

/** The respondent form for a builder document (what GET /r/<token>/form returns, minus database ids). */
export function toForm(doc) {
  return {
    title: doc.title || 'Untitled survey',
    description: doc.intro || null,
    requireLogin: false,
    sections: doc.sections
      .filter((s) => s.questions.length)
      .map((s) => ({
        title: s.title || null,
        questions: s.questions.map((q) => ({
          qid: q.qid,
          text: q.text || '(question text)',
          type: q.type,
          required: !!q.required,
          showIf: q.showIf || null,
          config: q.config || null,
          options: ['SINGLE_CHOICE', 'MULTIPLE_CHOICE', 'OTHER'].includes(q.type)
            ? q.options.map((o) => ({ value: o.value, text: o.text || '(option)', allowOther: o.allowOther ? true : undefined }))
            : undefined,
        })),
      })),
  };
}

/** Sends the document to the preview iframe (same origin). Re-sent after the frame loads. */
export function createPreview(frame) {
  let latest = null;
  let ready = false;
  const post = () => {
    if (ready && latest && frame.contentWindow) frame.contentWindow.postMessage({ type: 'survey-preview', form: latest }, location.origin);
  };
  frame.addEventListener('load', () => { ready = true; post(); });
  return {
    update(doc) { latest = toForm(doc); post(); },
  };
}
