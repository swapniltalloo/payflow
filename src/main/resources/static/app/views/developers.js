import { get, post, del } from '../api.js';
import { h, page, table, time, form, field, busy, copy, toast } from '../ui.js';

export async function developers() {
  const list = h('div');
  const refresh = async () => {
    const keys = await get('/api-keys');
    list.replaceChildren(keys.length ? table(['Name', 'Starts with', 'Last used', '>'], keys.map(row)) : h('p.empty', {}, 'No keys yet.'));
  };
  const slot = h('div');
  const create = form([field('Name', h('input', { name: 'name', required: true, maxLength: 100, placeholder: 'Production server' }))], 'Create key', async ({ name }) => {
    const created = await post('/api-keys', { name });
    slot.replaceChildren(h('div.secret', {}, h('b', {}, 'Copy this key now. It will not be shown again.'), h('code', {}, created.apiKey),
      h('div.row', {}, h('button.btn.primary', { onclick: () => copy(created.apiKey) }, 'Copy key'), h('button.btn', { onclick: () => slot.replaceChildren() }, 'I saved it'))));
    await refresh();
  });
  create.className = 'stack';

  const revoke = (key) => (event) => {
    if (event.target.dataset.sure) return busy(event.target, async () => { await del(`/api-keys/${key.id}`); toast('Key revoked'); await refresh(); });
    event.target.dataset.sure = 'yes';
    event.target.textContent = 'Confirm revoke';
  };
  const row = (k) => h('tr', {}, h('td', {}, h('b', {}, k.name)), h('td.mono', {}, k.keyPrefix),
    h('td.dim.num', {}, k.lastUsedAt ? time(k.lastUsedAt) : 'Never'),
    h('td.right', {}, k.revoked ? h('span.dim', {}, 'Revoked') : h('button.btn', { onclick: revoke(k) }, 'Revoke')));
  await refresh();

  const sample = `curl -X POST ${location.origin}/api/v1/payments \\
  -H "X-API-Key: YOUR_KEY" \\
  -H "Idempotency-Key: order-1001" \\
  -H "Content-Type: application/json" \\
  -d '{"amount": 49900, "currency": "INR"}'`;

  return [page('Developers', 'Connect your own server to PayFlow.', h('a.btn', { href: '/swagger-ui.html', target: '_blank', rel: 'noopener' }, 'API reference')),
    h('div.split', {},
      h('div.stack', {},
        h('section.panel', {}, h('header', {}, h('h2', {}, 'Create a payment'), h('button.btn.quiet', { onclick: () => copy(sample) }, 'Copy')), h('pre', { tabIndex: 0 }, sample),
          h('p.dim', { style: 'margin-top:12px' }, 'Amounts are whole numbers in the smallest unit: 49900 is ₹499.00. Repeating the request with the same key returns the same payment.')),
        h('section.panel', {}, h('header', {}, h('h2', {}, 'API keys')), list)),
      h('section.panel', {}, h('header', {}, h('h2', {}, 'New API key')), slot, create))];
}
