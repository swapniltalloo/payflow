// Small helpers for building pages. Text is always inserted as text, never as HTML,
// so data from the server cannot inject scripts.

export function h(tag, props = {}, ...children) {
  const [name, ...classes] = tag.split('.');
  const el = document.createElement(name || 'div');
  if (classes.length) el.className = classes.join(' ');
  for (const [key, value] of Object.entries(props ?? {})) {
    if (value === undefined || value === null || value === false) continue;
    if (key.startsWith('on')) el.addEventListener(key.slice(2), value);
    else if (key in el && !key.startsWith('aria') && key !== 'list') el[key] = value;
    else el.setAttribute(key, value === true ? '' : value);
  }
  el.append(...children.flat().filter((c) => c !== null && c !== undefined && c !== false));
  return el;
}

export function s(tag, attrs = {}, ...children) {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [key, value] of Object.entries(attrs)) el.setAttribute(key, value);
  el.append(...children);
  return el;
}

const ICONS = {
  overview: 'M3 12l9-8 9 8M6 10v10h12V10', payments: 'M3 6h18v12H3zM3 10h18M7 15h4',
  ledger: 'M5 3h14v18H5zM9 8h6M9 12h6M9 16h3', lab: 'M9 3h6M10 3v6l-6 11h16L14 9V3M7 15h10',
  developers: 'M8 7l-5 5 5 5M16 7l5 5-5 5M14 4l-4 16', platform: 'M12 3l8 3v6c0 5-4 8-8 9-4-1-8-4-8-9V6zM9 12l2 2 4-4',
  check: 'M4 12l5 5L20 6', clock: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 7v5l3 3', cross: 'M5 5l14 14M19 5L5 19',
  ring: 'M12 5a7 7 0 100 14 7 7 0 000-14z', back: 'M9 8l-5 4 5 4M4 12h11a5 5 0 010 10',
  AUDIT: 'M6 3h9l4 4v14H6zM9 12h7M9 16h7', WEBHOOK: 'M4 12h13M12 6l6 6-6 6M21 4v16',
  LEDGER: 'M12 4v16M5 8h14M5 8l-2 6h5zM19 8l-3 6h5z', EVENT: 'M4 6h16v12H4zM4 7l8 6 8-6',
};
export const icon = (name) => s('svg', { viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor',
  'stroke-width': 2, 'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true' }, s('path', { d: ICONS[name] }));

const STATUS = {
  CREATED: ['flat', 'ring', 'Created'], PROCESSING: ['wait', 'clock', 'Processing'], PENDING: ['wait', 'clock', 'Pending'],
  RECEIVED: ['wait', 'clock', 'Waiting'], SUCCEEDED: ['good', 'check', 'Succeeded'], PROCESSED: ['good', 'check', 'Applied'],
  SENT: ['good', 'check', 'Sent to Kafka'], BALANCED: ['good', 'check', 'Balanced'], FAILED: ['bad', 'cross', 'Failed'],
  PARTIALLY_REFUNDED: ['flat', 'back', 'Part refunded'], REFUNDED: ['flat', 'back', 'Refunded'], IGNORED: ['flat', 'ring', 'Ignored'],
};
export const statusName = (status) => STATUS[status]?.[2] ?? status;
export function status(value) {
  const [tone, glyph, label] = STATUS[value] ?? ['flat', 'ring', value];
  return h(`span.status.${tone}`, {}, icon(glyph), label);
}

const digits = (currency) => new Intl.NumberFormat('en', { style: 'currency', currency }).resolvedOptions().maximumFractionDigits;
/** 49900 + INR -> ₹499.00. Amounts stay integers until the moment they are shown. */
export const money = (minor, currency, options) => new Intl.NumberFormat(currency === 'INR' ? 'en-IN' : 'en-US',
  { style: 'currency', currency, ...options }).format(minor / 10 ** digits(currency));

/** "499.5" + INR -> 49950, working on text so no floating-point rounding can happen. */
export function toMinor(text, currency) {
  const places = digits(currency);
  const match = text.trim().replaceAll(',', '').match(/^(\d+)(?:\.(\d+))?$/);
  if (!match || (match[2] ?? '').length > places) return null;
  const value = Number(match[1] + (match[2] ?? '').padEnd(places, '0'));
  return Number.isSafeInteger(value) && value > 0 ? value : null;
}

export const time = (iso) => new Date(iso).toLocaleString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
export const clock = (iso) => new Date(iso).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit' });
export const short = (id) => id.slice(0, 8);

export function toast(message, bad = false) {
  const el = h(`div.toast${bad ? '.bad' : ''}`, {}, message);
  document.getElementById('toasts').append(el);
  setTimeout(() => el.remove(), bad ? 6500 : 3500);
}

/** Disables the button while work runs and shows any error. */
export async function busy(button, work) {
  button.disabled = true;
  try { return await work(); }
  catch (error) { toast(error.message, true); }
  finally { button.disabled = false; }
}

export function dialog(content, className = '') {
  const el = h('dialog', { className, onclose: () => el.remove(), onclick: (e) => e.target === el && el.close() }, content);
  document.body.append(el);
  el.showModal();
  return el;
}

export const field = (label, control) => h('label.field', {}, label, control);

/** Builds a form that shows errors next to its button instead of in a toast. */
export function form(fields, submitLabel, onsubmit) {
  const error = h('p.form-error', { role: 'alert', hidden: true });
  const button = h('button.btn.primary', { type: 'submit' }, submitLabel);
  return h('form', {
    onsubmit: async (event) => {
      event.preventDefault();
      error.hidden = true;
      button.disabled = true;
      try { await onsubmit(Object.fromEntries(new FormData(event.target))); }
      catch (e) { error.textContent = e.message; error.hidden = false; }
      finally { button.disabled = false; }
    },
  }, ...fields, error, button);
}

export const table = (headers, rows) => h('div.table-wrap', {}, h('table', {},
  h('thead', {}, h('tr', {}, headers.map((x) => h(x.startsWith('>') ? 'th.right' : 'th', {}, x.replace('>', ''))))),
  h('tbody', {}, rows)));

export async function copy(text) {
  try { await navigator.clipboard.writeText(text); toast('Copied'); }
  catch { toast('Copying is blocked here. Select the text instead.', true); }
}

export const page = (title, text, ...actions) => h('header.head', {}, h('div', {}, h('h1', {}, title), text && h('p', {}, text)),
  h('div.row', {}, actions));
