import { get, post, sandboxEnabled } from '../api.js';
import { h, icon, money, toMinor, status, statusName, clock, time, dialog, form, field, busy, toast, table, copy } from '../ui.js';
import { rosette } from '../guilloche.js';

const KINDS = { AUDIT: 'Audit log', WEBHOOK: 'Gateway webhook', LEDGER: 'Ledger', EVENT: 'Outbox event' };

export async function payment(id, reload) {
  const [p, trace, refunds, sandbox] = await Promise.all([get(`/payments/${id}`), get(`/payments/${id}/trace`), get(`/payments/${id}/refunds?size=50`), sandboxEnabled()]);
  const left = p.amount - p.refundedAmount;
  const act = (path, body) => (event) => busy(event.target, async () => { await post(path, body); await reload(); });

  const actions = [];
  if (p.status === 'CREATED') actions.push(h('button.btn.primary', { onclick: act(`/payments/${id}/initiate`) }, 'Send to gateway'));
  if (p.status === 'PROCESSING' && sandbox) actions.push(h('button.btn.primary', { onclick: () => checkout(p, reload) }, 'Open checkout'));
  if (p.status === 'PROCESSING' && !sandbox) actions.push(h('span.dim', {}, 'Waiting for the gateway to confirm'));
  if (['SUCCEEDED', 'PARTIALLY_REFUNDED'].includes(p.status) && left > 0) actions.push(h('button.btn', { onclick: () => refund(p, left, reload) }, 'Refund'));

  return [
    h('div.row.spread', {}, h('a', { href: '#/payments' }, 'All payments'), h('div.row', {}, actions)),
    h('section.note', {}, rosette(id),
      h('div', {}, h('div.row', {}, status(p.status)), h('p.amount.num', { style: 'margin-top:14px' }, money(p.amount, p.currency)),
        p.refundedAmount > 0 && h('p.dim.num', { style: 'margin-top:8px' }, `${money(p.refundedAmount, p.currency)} refunded, ${money(left, p.currency)} left`)),
      h('div.stack', {}, lifecycle(p), h('div', {}, h('button.btn.quiet', { style: 'padding:0', title: 'Copy payment ID', onclick: () => copy(p.id) }, h('span.serial', {}, p.id))))),
    h('div.split', {},
      h('section.panel', {}, h('header', {}, h('h2', {}, 'Everything that happened'), h('span.dim', {}, `${trace.length} records`)), timeline(trace)),
      h('div.stack', {},
        h('dl.panel.stats', {}, [['Created', time(p.createdAt)], ['Gateway', p.gateway ?? 'Not sent yet'], ['Remaining', money(left, p.currency)]]
          .map(([name, value]) => h('div', {}, h('dt.dim', {}, name), h('dd.num', { style: 'font-size:15px' }, value)))),
        refunds.content.length > 0 && h('section.panel', {}, h('header', {}, h('h2', {}, 'Refunds')),
          table(['Status', '>Amount'], refunds.content.map((r) => h('tr', {}, h('td', {}, status(r.status), r.reason && h('div.dim', {}, r.reason)), h('td.right.num', {}, h('b', {}, money(r.amount, r.currency))))))))),
  ];
}

function lifecycle(p) {
  const order = ['CREATED', 'PROCESSING', p.status === 'FAILED' ? 'FAILED' : 'SUCCEEDED'];
  if (['PARTIALLY_REFUNDED', 'REFUNDED'].includes(p.status)) order.push(p.status);
  const at = order.indexOf(p.status);
  return h('ol.steps', {}, order.map((name, i) => h(`li${i <= at ? '.done' : ''}${name === 'FAILED' ? '.bad' : ''}`, {}, icon(i > at ? 'ring' : name === 'FAILED' ? 'cross' : 'check'), statusName(name))));
}

function timeline(steps) {
  const words = (text) => { const t = text.replaceAll('_', ' ').replaceAll('.', ' ').toLowerCase(); return t[0].toUpperCase() + t.slice(1); };
  // The ledger stores 249950 INR; people read ₹2,499.50.
  const detail = (step) => {
    if (step.kind === 'LEDGER') return step.detail.replace(/(DEBIT|CREDIT) (\d+) ([A-Z]{3})/g, (_, side, minor, currency) => `${side.toLowerCase()} ${money(Number(minor), currency)}`);
    if (step.kind === 'EVENT' && step.status === 'SENT') return 'published to payment.events';
    return (step.detail ?? '').replaceAll(',', ', ');
  };
  return h('ol.trace', {}, steps.map((step) => h(`li.${step.kind}`, {}, h('time', {}, clock(step.at)), icon(step.kind),
    h('div', {}, h('div.row.spread', {}, h('b', {}, words(step.title)), step.kind === 'AUDIT' ? h('span.dim', { style: 'font-size:13px' }, KINDS.AUDIT) : status(step.status)),
      h('p', {}, step.kind === 'AUDIT' ? detail(step) : `${KINDS[step.kind]}: ${detail(step)}`)))));
}

function checkout(p, reload) {
  const pay = (outcome) => (event) => busy(event.target, async () => {
    const result = await post(`/sandbox/payments/${p.id}/checkout`, { outcome });
    box.close();
    toast(result.status === 'PROCESSED' ? 'The gateway sent a signed webhook and it was applied' : 'The webhook was received but not applied');
    await reload();
  });
  const box = dialog(h('div.stack', {}, h('h2', {}, 'Mock gateway checkout'),
    h('p.dim', {}, 'You are now the customer. No real money moves. Your choice reaches PayFlow as a signed webhook.'),
    h('p', { style: 'font-size:34px;font-weight:750' }, money(p.amount, p.currency)),
    h('button.btn.primary.big', { onclick: pay('SUCCEEDED') }, 'Pay now'), h('button.btn', { onclick: pay('FAILED') }, 'Decline the card')));
}

function refund(p, left, reload) {
  const key = crypto.randomUUID?.() ?? crypto.getRandomValues(new Uint32Array(4)).join('-');
  const plain = (minor) => money(minor, p.currency).replace(/[^\d.]/g, '');
  const box = dialog(form([h('h2', {}, 'Refund'), h('p.dim', {}, `Up to ${money(left, p.currency)} can be refunded.`),
    field('Amount', h('input', { name: 'amount', inputMode: 'decimal', value: plain(left), required: true })),
    field('Reason (optional)', h('input', { name: 'reason', maxLength: 255 }))], 'Refund', async ({ amount, reason }) => {
    const minor = toMinor(amount, p.currency);
    if (!minor) throw new Error('Enter an amount such as 499 or 499.50');
    const result = await post(`/payments/${p.id}/refunds`, { amount: minor, reason: reason || null }, { 'Idempotency-Key': key });
    box.close();
    toast(result.status === 'SUCCEEDED' ? 'Refunded' : 'The gateway has not confirmed yet. PayFlow keeps checking.');
    await reload();
  }));
}
