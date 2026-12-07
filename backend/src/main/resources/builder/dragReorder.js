// Drag to reorder with the native HTML5 drag and drop events (no library). Items are dragged by their
// handle; the keyboard and touch alternative is the Move up / Move down buttons the builder also renders.

/**
 * @param root          element that contains the lists
 * @param opts.listSelector  a list of items (a section's questions); needs data-si
 * @param opts.itemSelector  one draggable item; needs data-qid
 * @param opts.handleSelector the grip inside an item that starts a drag
 * @param opts.onMove   ({from:{si,qi}, to:{si,qi}}) called on drop; `to.qi` is the index after removal
 * @returns {() => void} remove the listeners
 */
export function enableDragReorder(root, opts) {
  let dragging = null; // {si, qi, el}
  const items = (list) => [...list.querySelectorAll(opts.itemSelector)];

  function onMouseDown(ev) {
    const item = ev.target.closest && ev.target.closest(opts.itemSelector);
    if (!item) return;
    // only a drag that starts on the handle may drag the card, so text selection in inputs still works
    item.draggable = !!ev.target.closest(opts.handleSelector);
  }

  function onDragStart(ev) {
    const item = ev.target.closest && ev.target.closest(opts.itemSelector);
    if (!item) return;
    const list = item.closest(opts.listSelector);
    dragging = { si: Number(list.dataset.si), qi: items(list).indexOf(item), el: item };
    item.classList.add('dragging');
    if (ev.dataTransfer) {
      ev.dataTransfer.effectAllowed = 'move';
      try { ev.dataTransfer.setData('text/plain', item.dataset.qid || ''); } catch (e) { /* some browsers refuse */ }
    }
  }

  /** Where a drop at this event would land: {si, qi} in the target list (after removing the dragged item). */
  function target(ev) {
    const list = (ev.target.closest && (ev.target.closest(opts.listSelector))) || null;
    if (!list) return null;
    const si = Number(list.dataset.si);
    let qi = 0;
    for (const it of items(list)) {
      if (it === dragging.el) continue;
      const r = it.getBoundingClientRect();
      const mid = r.top + r.height / 2;
      if (ev.clientY === undefined || ev.clientY > mid || (r.height === 0 && ev.clientY >= r.top)) qi++;
    }
    return { si, qi };
  }

  function onDragOver(ev) {
    if (!dragging) return;
    if (ev.target.closest && ev.target.closest(opts.listSelector)) {
      ev.preventDefault();
      if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'move';
    }
  }

  function onDrop(ev) {
    if (!dragging) return;
    const to = target(ev);
    const from = { si: dragging.si, qi: dragging.qi };
    end();
    if (!to) return;
    ev.preventDefault();
    if (from.si === to.si && from.qi === to.qi) return;
    opts.onMove({ from, to });
  }

  function end() {
    if (dragging) { dragging.el.classList.remove('dragging'); dragging.el.draggable = false; }
    dragging = null;
  }

  root.addEventListener('mousedown', onMouseDown);
  root.addEventListener('dragstart', onDragStart);
  root.addEventListener('dragover', onDragOver);
  root.addEventListener('drop', onDrop);
  root.addEventListener('dragend', end);
  return () => {
    root.removeEventListener('mousedown', onMouseDown);
    root.removeEventListener('dragstart', onDragStart);
    root.removeEventListener('dragover', onDragOver);
    root.removeEventListener('drop', onDrop);
    root.removeEventListener('dragend', end);
  };
}
