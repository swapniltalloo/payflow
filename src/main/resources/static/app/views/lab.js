import { raw, post, get, sandboxEnabled } from '../api.js';
import { h, busy, page, icon } from '../ui.js';

const newId = () => crypto.getRandomValues(new Uint32Array(3)).join('');
const together = (count, request) => Promise.all(Array.from({ length: count }, request));
const count = (results, status) => results.filter((r) => r.status === status).length;

async function readyPayment() {
  const payment = await post('/payments', { amount: 50000, currency: 'INR' });
  await post(`/payments/${payment.id}/initiate`);
  return payment.id;
}
async function paidPayment() {
  const id = await readyPayment();
  await post(`/sandbox/payments/${id}/checkout`, { outcome: 'SUCCEEDED' });
  return id;
}

// Each test sends real requests and returns { calls, passed, verdict }. Verdicts are calculated from the replies.
const TESTS = [
  {
    title: 'Click "Pay" six times at once', text: 'Six identical requests with one idempotency key leave at the same moment.',
    async run() {
      const key = `lab-${newId()}`;
      const calls = await together(6, () => raw('POST', '/payments', { body: { amount: 49900, currency: 'INR' }, headers: { 'Idempotency-Key': key } }));
      const ids = new Set(calls.map((c) => c.body?.id));
      return { calls, passed: ids.size === 1 && count(calls, 201) === 1 && count(calls, 200) === 5, verdict: `${calls.length} requests, ${ids.size} payment${ids.size === 1 ? '' : 's'}` };
    },
  },
  {
    title: 'Refund the same money five times', sandbox: true, text: 'Five full refunds of one payment race each other, each with its own key.',
    async run() {
      const id = await paidPayment();
      const calls = await together(5, () => raw('POST', `/payments/${id}/refunds`, { body: { amount: 50000 }, headers: { 'Idempotency-Key': `lab-${newId()}` } }));
      const { refundedAmount, amount } = await get(`/payments/${id}`);
      return { calls, id, passed: count(calls, 201) === 1 && count(calls, 409) === 4 && refundedAmount === amount, verdict: `${count(calls, 201)} refund paid out, ${count(calls, 409)} refused` };
    },
  },
  {
    title: 'Deliver one webhook five times', sandbox: true, text: 'Gateways repeat webhooks. Five copies of "payment succeeded" arrive together.',
    async run() {
      const id = await readyPayment();
      const calls = await together(5, () => raw('POST', `/sandbox/payments/${id}/checkout`, { body: { outcome: 'SUCCEEDED' } }));
      const credits = (await get(`/payments/${id}/trace`)).filter((step) => step.kind === 'LEDGER').length;
      return { calls, id, label: (c) => (c.body?.duplicate ? 'duplicate' : 'applied'), passed: credits === 1 && count(calls, 200) === 5, verdict: `5 deliveries, credited ${credits} time${credits === 1 ? '' : 's'}` };
    },
  },
  {
    title: 'Forge a webhook', text: 'Claims a payment succeeded, signed with the wrong secret.',
    async run() {
      const payment = await post('/payments', { amount: 50000, currency: 'INR' });
      const { gatewayOrderId } = await post(`/payments/${payment.id}/initiate`);
      const call = await raw('POST', '/webhooks/mock', { token: null, headers: { 'X-Webhook-Signature': 'f'.repeat(64) },
        body: { eventId: `evt_forged_${newId()}`, eventType: 'payment.succeeded', gatewayOrderId } });
      const { status } = await get(`/payments/${payment.id}`);
      return { calls: [call], id: payment.id, passed: call.status === 401 && status === 'PROCESSING', verdict: status === 'PROCESSING' ? 'Rejected. The payment did not change' : `The payment became ${status}` };
    },
  },
  {
    title: "Open another merchant's payment", text: 'A second account is created and asks for your payment by its exact ID.',
    async run() {
      const payment = await post('/payments', { amount: 50000, currency: 'INR' });
      const id = newId();
      const other = await raw('POST', '/auth/register', { token: null, body: { name: 'Curious Shop', email: `lab-${id}@example.com`, password: `Lab-${id}` } });
      const call = await raw('GET', `/payments/${payment.id}`, { token: other.body.token });
      return { calls: [call], id: payment.id, passed: call.status === 404, verdict: call.status === 404 ? 'Not found. It does not even reveal that the payment exists' : 'The payment was visible' };
    },
  },
];

export async function lab() {
  const sandbox = await sandboxEnabled();
  return [page('Failure lab', 'Attack the running system. These are real requests against this server, and the numbers are its real answers.'),
    h('div.lab', {}, TESTS.filter((t) => sandbox || !t.sandbox).map(card))];
}

function card(test) {
  const output = h('div.calls', { 'aria-live': 'polite' }, h('span.dim', {}, 'Results appear here.'));
  const button = h('button.btn', {
    onclick: () => busy(button, async () => {
      output.replaceChildren(h('span.dim', {}, 'Sending requests'));
      let result;
      try { result = await test.run(); }
      catch (error) { output.replaceChildren(h('span.dim', {}, 'The test could not finish.')); throw error; }
      const limited = result.calls.some((c) => c.status === 429);
      output.replaceChildren(
        ...result.calls.map((c, i) => h(`div.call.${c.status < 300 ? 'ok' : 'no'}`, { style: `animation-delay:${i * 60}ms` }, h('b', {}, c.status),
          result.label && c.status < 300 ? result.label(c) : { 200: 'OK', 201: 'Created', 401: 'Unauthorized', 404: 'Not found', 409: 'Conflict', 429: 'Rate limited' }[c.status] ?? 'Error')),
        h('div.verdict', {}, h(`span.status.${result.passed ? 'good' : 'bad'}`, { style: 'font-size:15px' }, icon(result.passed ? 'check' : 'cross'),
          limited ? 'The rate limiter stepped in. Wait a minute and run it again' : result.verdict),
        result.id && h('a', { href: `#/payments/${result.id}` }, 'See what happened')));
    }),
  }, 'Run');
  return h('section.panel.test', {}, h('div', {}, h('h2', {}, test.title), h('p', {}, test.text), button), output);
}
