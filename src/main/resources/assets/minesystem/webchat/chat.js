(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const log = $('transcript'), input = $('message'), send = $('send'), older = $('older');
  const model = $('model'), reasoning = $('reasoning'), context = $('context'), fallback = $('fallback');
  const referenceButton = document.createElement('button'), referenceDraft = document.createElement('div');
  referenceButton.type = 'button'; referenceButton.className = 'reference-add';
  referenceButton.textContent = '＋引用'; referenceButton.title = '返回原生界面选择或移除引用，保留文字草稿';
  referenceDraft.className = 'reference-draft'; referenceDraft.hidden = true;
  input.parentElement.insertBefore(referenceDraft, input);
  send.parentElement.insertBefore(referenceButton, send.parentElement.firstChild);
  const safeTags = new Set(['div','span','pre','p','br','strong','em','ul','ol','li','button','table','thead','tbody','tr','td','th','code']);
  const heads = new Set(['tool-head','tool-group-head','card-head']);
  // Motion is scoped to explicit scrolling, never to history-anchor corrections.
  // BEGIN scroll motion (pure clock/element seam exercised by the offline tests)
  function createScrollMotion({ requestFrame, cancelFrame, now, reduced, settled }) {
    let frame = null, current = null;
    const clamp = (element, value) => Math.max(0, Math.min(Math.max(0, element.scrollHeight - element.clientHeight), value));
    function cancel() {
      if (frame !== null) cancelFrame(frame);
      frame = null; current = null;
    }
    function tick(time) {
      frame = null;
      if (!current) return;
      const { element, from, target, start, kind } = current;
      const progress = Math.max(0, Math.min(1, (time - start) / 160));
      element.scrollTop = clamp(element, from + (target - from) * (1 - (1 - progress) ** 3));
      if (progress < 1) frame = requestFrame(tick);
      else { current = null; settled?.(kind); }
    }
    function to(element, target, kind = 'follow', immediate = false) {
      target = clamp(element, target);
      if (!immediate && current?.element === element && current.kind === kind && current.target === target) return;
      cancel();
      if (immediate || reduced() || Math.abs(target - element.scrollTop) < .5) {
        element.scrollTop = target; settled?.(kind); return;
      }
      current = { element, from: element.scrollTop, target, start: now(), kind };
      frame = requestFrame(tick);
    }
    return {
      to, cancel,
      active: element => current?.element === element,
      kind: () => current?.kind,
      target: element => current?.element === element ? current.target : element.scrollTop
    };
  }
  // END scroll motion
  let state = null, revision = null, rowsRevision = null, first = true, posting = false, disconnected = false;
  let pendingSend = null, pendingOlder = null, follow = true, pollTimer = null;
  let draftWanted = null, draftTask = null, tooltipPinned = false;
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
  const scrollMotion = createScrollMotion({
    requestFrame: callback => requestAnimationFrame(callback), cancelFrame: id => cancelAnimationFrame(id),
    now: () => performance.now(), reduced: () => reducedMotion.matches || document.hidden,
    settled: kind => { if (kind === 'wheel') follow = nearBottom(); }
  });
  function handToReader() {
    follow = false; scrollMotion.cancel();
    for (const row of log.querySelectorAll('.entering')) { row.classList.remove('entering'); delete row.dataset.entering; }
  }
  function wheelTarget(start, delta) {
    for (let element = start instanceof Element ? start : log; element && log.contains(element); element = element.parentElement) {
      if (element !== log && !/auto|scroll/.test(getComputedStyle(element).overflowY)) continue;
      const max = element.scrollHeight - element.clientHeight;
      if (max > 0 && (delta < 0 ? scrollMotion.target(element) > 0 : scrollMotion.target(element) < max)) return element;
      if (element === log) break;
    }
    return null;
  }
  const message = text => { $('feedback').textContent = text || ''; $('feedback').hidden = !text; };
  const nearBottom = () => log.scrollHeight - log.scrollTop - log.clientHeight < 24;
  const classes = value => String(value || '').split(/\s+/).filter(c => /^[\w-]+$/.test(c)).join(' ');
  function anchor() {
    const top = log.getBoundingClientRect().top;
    for (const row of log.children) if (row.dataset.nodeKey && row.getBoundingClientRect().bottom > top)
      return { key: row.dataset.nodeKey, top: row.getBoundingClientRect().top - top };
    return null;
  }
  function clickable(data) {
    return typeof data.action === 'string' && classes(data.classes).split(' ').some(c => heads.has(c));
  }
  function tagFor(data) { return clickable(data) ? 'button' : safeTags.has(data.tag) ? data.tag : 'span'; }
  function reconcile(parent, items) {
    const existing = new Map([...parent.children].map(el => [el.dataset.nodeKey, el]));
    let cursor = parent.firstChild;
    for (const data of items) {
      const key = String(data.key), tag = tagFor(data);
      let el = existing.get(key);
      existing.delete(key);
      if (el && el.localName !== tag) {
        const next = el.nextSibling;
        if (cursor === el) cursor = next;
        el.remove(); el = null;
      }
      if (!el) el = document.createElement(tag);
      el.dataset.nodeKey = key;
      const className = classes(data.classes) + (el.dataset.entering ? ' entering' : '');
      if (el.className !== className) el.className = className;
      const display = data.display === 'none' ? 'none' : '';
      if (el.style.display !== display) el.style.display = display;
      if (clickable(data)) { el.type = 'button'; el.dataset.action = data.action; }
      else delete el.dataset.action;
      const children = Array.isArray(data.children) ? data.children : [];
      if (children.length) reconcile(el, children);
      else {
        const text = String(data.text ?? '');
        if (el.textContent !== text || el.children.length) el.textContent = text;
      }
      if (el !== cursor) parent.insertBefore(el, cursor);
      cursor = el.nextSibling;
      // Expansion state is confirmed by Java, never guessed from a click.
      for (const head of el.children) if (head.dataset.action)
        head.setAttribute('aria-expanded', String(head.nextElementSibling?.style.display !== 'none'));
    }
    while (cursor) { const next = cursor.nextSibling; cursor.remove(); cursor = next; }
    for (const stale of existing.values()) stale.remove();
  }
  function renderRows(rows) {
    const saved = pendingOlder?.anchor || (!first && !nearBottom() && !follow ? anchor() : null);
    const bottom = first || (!pendingOlder && follow && (nearBottom() || scrollMotion.active(log)));
    const initial = first, previousKeys = new Set([...log.children].map(el => el.dataset.nodeKey));
    reconcile(log, rows);
    if (!rows.length) {
      const empty = document.createElement('div'); empty.className = 'empty';
      empty.textContent = state.labels?.empty || ''; log.appendChild(empty);
    }
    if (bottom) {
      // First load is a placement, not a fly-through of all the saved history.
      scrollMotion.to(log, log.scrollHeight, 'follow', initial);
      if (!initial && !reducedMotion.matches) for (const row of log.children) {
        if (previousKeys.has(row.dataset.nodeKey) || !row.matches('.msg')) continue;
        row.dataset.entering = 'true'; row.classList.add('entering');
        row.addEventListener('animationend', () => { row.classList.remove('entering'); delete row.dataset.entering; }, { once: true });
      }
    } else if (saved) {
      const row = [...log.children].find(el => el.dataset.nodeKey === saved.key);
      if (row) scrollMotion.to(log, log.scrollTop + row.getBoundingClientRect().top - log.getBoundingClientRect().top - saved.top, 'anchor', true);
    }
    first = false;
  }
  function options(select, items, selected) {
    items = Array.isArray(items) ? items : [];
    const signature = JSON.stringify(items);
    if (select.dataset.options !== signature) {
      const fragment = document.createDocumentFragment();
      for (const item of items) {
        const option = document.createElement('option');
        option.value = String(item.value ?? ''); option.textContent = String(item.label ?? item.value ?? '');
        fragment.appendChild(option);
      }
      select.replaceChildren(fragment); select.dataset.options = signature;
    }
    if ([...select.options].some(o => o.value === String(selected))) select.value = String(selected);
    select.disabled = disconnected || posting || !items.length;
  }
  function setText(el, value) { value = String(value ?? ''); if (el.textContent !== value) el.textContent = value; }
  function positionTooltip() {
    const tip = $('context-tooltip');
    if (tip.hidden) return;
    const rect = context.getBoundingClientRect(), box = tip.getBoundingClientRect();
    const margin = 6, gap = 6;
    const left = Math.max(margin, Math.min(innerWidth - box.width - margin, rect.left + rect.width / 2 - box.width / 2));
    const above = rect.top - box.height - gap;
    tip.style.left = `${left}px`;
    tip.style.top = `${Math.max(margin, Math.min(innerHeight - box.height - margin, above >= margin ? above : rect.bottom + gap))}px`;
  }
  function showTooltip(show) {
    const tip = $('context-tooltip');
    tip.hidden = !show || !tip.textContent;
    context.setAttribute('aria-expanded', String(!tip.hidden));
    if (!tip.hidden) positionTooltip();
  }
  function controls() {
    if (!state) { send.disabled = true; return; }
    const labels = state.labels || {};
    send.classList.toggle('busy', Boolean(state.busy));
    const sendLabel = state.busy ? labels.stop || 'Stop' : labels.send || 'Send';
    if (send.getAttribute('aria-label') !== sendLabel) send.setAttribute('aria-label', sendLabel);
    send.disabled = disconnected || posting || (!state.busy && (Boolean(pendingSend)
      || (!input.value.trim() && !state.referenceLabels?.length)));
    referenceButton.disabled = disconnected || posting || Boolean(pendingSend);
    referenceDraft.replaceChildren();
    for (const label of state.referenceLabels || []) {
      const chip = document.createElement('span'); chip.className = 'reference-chip';
      chip.textContent = String(label); referenceDraft.appendChild(chip);
    }
    referenceDraft.hidden = !state.referenceLabels?.length;
    const placeholder = state.placeholder || '';
    if (input.placeholder !== placeholder) input.placeholder = placeholder;
    options(model, state.models, state.model); options(reasoning, state.reasonings, state.reasoning);
    setText($('model-label'), labels.model || 'Model'); setText($('reasoning-label'), labels.reasoning || 'Reasoning');
    older.hidden = !state.hasOlder; older.disabled = posting || Boolean(pendingOlder) || disconnected;
    setText(older, labels.older || '');
    fallback.hidden = !disconnected; setText(fallback, labels.fallback || 'Use GUI');
    setText($('status'), disconnected ? labels.disconnected || 'Disconnected' : state.status || '');
    $('status').dataset.state = disconnected ? 'disconnected' : state.busy ? 'busy' : 'ready';
    const used = Number(state.used), limit = Number(state.limit);
    const pct = Number.isFinite(used) && Number.isFinite(limit) && limit > 0 ? Math.max(0, Math.min(100, used / limit * 100)) : null;
    const usage = `${pct ?? 0}%`;
    if (context.style.getPropertyValue('--usage') !== usage) context.style.setProperty('--usage', usage);
    const usagePct = String(pct ?? 0);
    if (context.style.getPropertyValue('--usage-pct') !== usagePct) context.style.setProperty('--usage-pct', usagePct);
    setText($('context-value'), pct === null ? '—' : `${Math.round(pct)}%`);
    const contextText = String(state.context || 'Context usage unavailable');
    context.setAttribute('aria-label', contextText);
    const tip = $('context-tooltip');
    if (tip.textContent !== contextText) {
      tip.textContent = contextText;
      if (!tooltipPinned && !context.matches(':hover, :focus')) showTooltip(false);
      if (!tip.hidden) positionTooltip();
    }
  }
  function update(data) {
    if (disconnected || state === null) message('');
    if (!data || !Array.isArray(data.rows)) throw new Error('Invalid chat state');
    const initial = state === null;
    const nextRowsRevision = data.rowsRevision ?? data.revision;
    const rowsChanged = initial || rowsRevision !== nextRowsRevision;
    state = data; disconnected = false; revision = data.revision;
    if (initial) input.value = data.draft || '';
    if (pendingSend && Number(data.sendReceipt) > pendingSend.receipt) {
      if (data.sendAccepted && input.value === pendingSend.value) input.value = '';
      if (data.sendAccepted && pendingSend.warned) message('');
      if (!data.sendAccepted) message(data.status || 'Message not accepted; draft retained.');
      pendingSend = null;
    }
    if (rowsChanged) { renderRows(data.rows); rowsRevision = nextRowsRevision; pendingOlder = null; }
    controls();
  }
  async function request(payload) {
    const response = await fetch(new URL('action', location.href), {
      method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload), signal: AbortSignal.timeout(4000)
    });
    const result = await response.json();
    if (!response.ok || result.ok !== true) throw new Error(`Action rejected (${response.status})`);
  }
  function syncDraft() {
    draftWanted = input.value;
    if (!draftTask) draftTask = (async () => {
      try {
        while (draftWanted !== null) {
          const value = draftWanted; draftWanted = null;
          await request({ type: 'draft', value });
        }
      } catch (_) { message(state?.labels?.disconnected || 'Draft retained in this page; connection lost.'); }
      finally { draftTask = null; }
    })();
    return draftTask;
  }
  async function post(payload) {
    if (posting) return false;
    posting = true; controls();
    try { await request(payload); message(''); return true; }
    catch (error) { message(error.message || 'Action failed; draft retained.'); return false; }
    finally { posting = false; controls(); }
  }
  async function submit() {
    if (posting || !state || disconnected) return;
    if (state.busy) { await post({ type: 'stop' }); return; }
    if (pendingSend || (!input.value.trim() && !state.referenceLabels?.length)) return;
    const value = input.value;
    pendingSend = { value, receipt: Number(state.sendReceipt || 0), at: Date.now() };
    await syncDraft();
    if (!await post({ type: 'send', value })) pendingSend = null;
    else { follow = true; scrollMotion.to(log, log.scrollHeight, 'follow'); }
    controls();
  }
  referenceButton.addEventListener('click', async () => {
    if (posting || pendingSend || disconnected) return;
    await syncDraft();
    await post({ type: 'references', value: input.value });
  });
  async function poll() {
    const started = Date.now();
    let refreshed = false;
    try {
      const url = new URL('state', location.href);
      if (revision !== null) url.searchParams.set('since', String(revision));
      const response = await fetch(url, { cache: 'no-store', credentials: 'same-origin', signal: AbortSignal.timeout(2500) });
      if (response.status === 204) {
        if (disconnected) { disconnected = false; message(''); refreshed = true; }
      } else {
        if (!response.ok) throw new Error(`State unavailable (${response.status})`);
        update(await response.json()); refreshed = true;
      }
      if (pendingSend && !pendingSend.warned && Date.now() - pendingSend.at > 6000) {
        pendingSend.warned = true; message('Client acknowledgement delayed; waiting before another send. Draft retained.'); refreshed = true;
      }
      if (pendingOlder && Date.now() - pendingOlder.at > 4000) { pendingOlder = null; refreshed = true; }
    } catch (_) { disconnected = true; message(state?.labels?.disconnected || 'Connecting to native chat…'); refreshed = true; }
    finally {
      if (refreshed) controls();
      const active = state?.busy || posting || pendingSend || pendingOlder;
      const delay = active ? 150 : 450;
      pollTimer = window.setTimeout(poll, Math.max(0, delay - (Date.now() - started)));
    }
  }
  $('composer').addEventListener('submit', e => { e.preventDefault(); submit(); });
  input.maxLength = 16384;
  input.addEventListener('input', () => { controls(); if (state && !disconnected) syncDraft(); });
  input.addEventListener('keydown', e => {
    e.stopPropagation();
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); submit(); }
  });
  log.addEventListener('wheel', event => {
    if (event.ctrlKey || event.metaKey || event.shiftKey || Math.abs(event.deltaX || 0) > Math.abs(event.deltaY || 0)) return;
    follow = false;
    const delta = Number(event.deltaY || 0);
    const target = wheelTarget(event.target, delta);
    if (!delta || !target) { scrollMotion.cancel(); return; }
    // Preserve precision touchpad momentum rather than applying a second easing curve.
    if (!event.cancelable || reducedMotion.matches || (!event.deltaMode && Math.abs(delta) < 40)) { handToReader(); return; }
    const unit = event.deltaMode === 1 ? (parseFloat(getComputedStyle(target).lineHeight) || 16) : event.deltaMode === 2 ? target.clientHeight : 1;
    event.preventDefault();
    scrollMotion.to(target, scrollMotion.target(target) + delta * unit, 'wheel');
  }, { passive: false });
  log.addEventListener('pointerdown', handToReader, { passive: true });
  log.addEventListener('keydown', event => {
    if (['ArrowUp','ArrowDown','PageUp','PageDown','Home','End',' '].includes(event.key)) handToReader();
  });
  log.addEventListener('scroll', () => { if (scrollMotion.kind() !== 'wheel' && nearBottom()) follow = true; }, { passive: true });
  reducedMotion.addEventListener('change', () => scrollMotion.cancel());
  document.addEventListener('visibilitychange', () => { if (document.hidden) scrollMotion.cancel(); });
  log.addEventListener('click', e => {
    const head = e.target.closest('[data-action]');
    if (head && log.contains(head)) post({ type: 'click', target: head.dataset.action });
  });
  context.addEventListener('pointerenter', () => { if (!tooltipPinned) showTooltip(true); });
  context.addEventListener('pointerleave', () => { if (!tooltipPinned && !context.matches(':focus')) showTooltip(false); });
  context.addEventListener('focus', () => showTooltip(true));
  context.addEventListener('blur', () => { if (!tooltipPinned && !context.matches(':hover')) showTooltip(false); });
  context.addEventListener('click', () => { tooltipPinned = !tooltipPinned; showTooltip(tooltipPinned); });
  context.addEventListener('keydown', e => {
    if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); context.click(); }
  });
  document.addEventListener('keydown', e => {
    if (e.key === 'Escape') { tooltipPinned = false; showTooltip(false); context.blur(); }
  });
  window.addEventListener('resize', positionTooltip, { passive: true });
  window.addEventListener('scroll', positionTooltip, { passive: true, capture: true });
  older.addEventListener('click', async () => {
    if (pendingOlder || !state?.hasOlder) return;
    handToReader();
    pendingOlder = { anchor: anchor(), at: Date.now() }; follow = false;
    if (!await post({ type: 'older' })) pendingOlder = null;
    controls();
  });
  model.addEventListener('change', () => post({ type: 'model', value: model.value }));
  reasoning.addEventListener('change', () => post({ type: 'reasoning', value: reasoning.value }));
  fallback.addEventListener('click', async () => { await syncDraft(); await post({ type: 'fallback', value: input.value }); });
  controls(); poll();
})();
