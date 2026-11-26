import { randomUUID } from 'node:crypto';

const BASE = (process.env.OWNER_DEMO_BASE ?? process.env.DEMO_BASE ?? 'http://localhost:3000').replace(/\/+$/, '');
const USER = process.env.OWNER_USER ?? 'owner';
const PASSWORD = process.env.OWNER_PASSWORD ?? 'demo-pass-2026';
const AUTH = `Basic ${Buffer.from(`${USER}:${PASSWORD}`).toString('base64')}`;

let checks = 0;
const failures = [];

function expect(name, condition, detail = '') {
  checks += 1;
  if (condition) {
    console.log(`PASS  ${name}${detail ? ` — ${detail}` : ''}`);
  } else {
    failures.push(name);
    console.log(`FAIL  ${name}${detail ? ` — ${detail}` : ''}`);
  }
  return Boolean(condition);
}

function must(name, condition, detail = '') {
  if (!expect(name, condition, detail)) {
    throw new Error(`${name}: ${detail}`);
  }
}

function safeParse(text) {
  try {
    return text ? JSON.parse(text) : null;
  } catch {
    return null;
  }
}

async function call(path, { method = 'GET', body, auth = true } = {}) {
  const requestId = `smoke-${randomUUID()}`;
  const headers = { 'x-request-id': requestId };
  if (auth) headers.authorization = AUTH;
  if (body !== undefined) headers['content-type'] = 'application/json';
  const response = await fetch(`${BASE}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  return {
    status: response.status,
    body: safeParse(text),
    requestId: response.headers.get('x-request-id') ?? requestId,
  };
}

function statusDetail(response) {
  return `status=${response.status} body=${JSON.stringify(response.body)}`;
}

async function main() {
  console.log(`Owner API smoke target: ${BASE}`);

  const unauth = await call('/api/owner/catalog', { auth: false });
  must('owner auth rejects missing Basic credentials', unauth.status === 401, statusDetail(unauth));
  expect('unauthorized error code is UNAUTHORIZED', unauth.body?.code === 'UNAUTHORIZED');

  const session = await call('/api/owner/session');
  must('session endpoint accepts owner credentials', session.status === 200, statusDetail(session));
  expect('session reports authenticated owner', session.body?.authenticated === true
    && session.body?.username === USER);
  expect('session reports a catalog source', ['upstream', 'fallback'].includes(session.body?.catalogSource));

  const catalog = await call('/api/owner/catalog');
  must('catalog read succeeds', catalog.status === 200, statusDetail(catalog));
  const originalItems = catalog.body?.items ?? [];
  must('catalog has seeded items', originalItems.length >= 3, `items=${originalItems.length}`);
  const cappuccino = originalItems.find((item) => item.id === 'cappuccino');
  const croissant = originalItems.find((item) => item.id === 'croissant');
  must('cappuccino and croissant exist for pricing check', Boolean(cappuccino && croissant));
  const offer = (catalog.body.comboOffers ?? []).find((entry) => entry.active
    && entry.firstItemId === 'cappuccino' && entry.secondItemId === 'croissant');
  must('active 1+1 offer exists', Boolean(offer));

  const original = {
    priceMinor: cappuccino.priceMinor,
    availableStock: cappuccino.availableStock,
    available: cappuccino.available,
    version: cappuccino.version,
  };

  const patched = await call('/api/owner/catalog/cappuccino', {
    method: 'PATCH',
    body: { priceMinor: 555, availableStock: 7, available: true },
  });
  must('catalog PATCH succeeds', patched.status === 200, statusDetail(patched));
  expect('PATCH updates price/stock/availability', patched.body.priceMinor === 555
    && patched.body.availableStock === 7 && patched.body.available === true);
  expect('PATCH increments local version', patched.body.version === original.version + 1,
    `${original.version} -> ${patched.body.version}`);

  const patchedRequestId = patched.requestId;

  const restocked = await call('/api/owner/catalog/cappuccino/stock', {
    method: 'POST',
    body: { delta: 3, reason: 'smoke restock' },
  });
  must('stock restock succeeds', restocked.status === 200, statusDetail(restocked));
  expect('restock adds delta', restocked.body.availableStock === 10);

  const consumed = await call('/api/owner/catalog/cappuccino/stock', {
    method: 'POST',
    body: { delta: -3, reason: 'smoke adjust back' },
  });
  must('stock decrement succeeds', consumed.status === 200, statusDetail(consumed));
  expect('decrement subtracts delta', consumed.body.availableStock === 7);

  const created = await call('/api/owner/demo/orders', {
    method: 'POST',
    body: {
      customerName: 'Smoke Customer',
      items: [
        { itemId: 'cappuccino', quantity: 1 },
        { itemId: 'croissant', quantity: 1 },
      ],
    },
  });
  must('simulated order creation succeeds', created.status === 201, statusDetail(created));
  const orderId = created.body?.id;
  const expectedTotal = 555 + croissant.priceMinor - Math.max(0, 555 + croissant.priceMinor - offer.bundlePriceMinor);
  expect('simulated pricing uses current overlay and offer', created.body?.totalMinor === expectedTotal,
    `total=${created.body?.totalMinor} expected=${expectedTotal}`);
  expect('new order starts PENDING_PAYMENT', created.body?.status === 'PENDING_PAYMENT');

  const pendingQuery = await call('/api/owner/orders?status=PENDING_PAYMENT&customer=Smoke');
  must('order query by status and customer succeeds', pendingQuery.status === 200, statusDetail(pendingQuery));
  expect('query contains the new order', (pendingQuery.body?.orders ?? []).some((order) => order.id === orderId));

  const lookedUp = await call(`/api/owner/orders/${encodeURIComponent(orderId)}`);
  must('order lookup by id succeeds', lookedUp.status === 200, statusDetail(lookedUp));
  expect('lookup returns the same order', lookedUp.body?.id === orderId);

  const declined = await call(`/api/owner/demo/orders/${encodeURIComponent(orderId)}/pay`, {
    method: 'POST',
    body: { outcome: 'DECLINE' },
  });
  must('DECLINE outcome succeeds', declined.status === 200, statusDetail(declined));
  expect('DECLINE keeps order pending', declined.body?.order?.status === 'PENDING_PAYMENT');

  const catalogBeforePay = await call('/api/owner/catalog');
  const stockBeforePay = (catalogBeforePay.body?.items ?? []).find((item) => item.id === 'cappuccino')?.availableStock;

  const approved = await call(`/api/owner/demo/orders/${encodeURIComponent(orderId)}/pay`, {
    method: 'POST',
    body: { outcome: 'APPROVE' },
  });
  must('APPROVE outcome succeeds', approved.status === 200, statusDetail(approved));
  expect('APPROVE transitions order to PAID', approved.body?.order?.status === 'PAID'
    && Boolean(approved.body?.order?.paidAt));

  const catalogAfterPay = await call('/api/owner/catalog');
  const stockAfterPay = (catalogAfterPay.body?.items ?? []).find((item) => item.id === 'cappuccino')?.availableStock;
  expect('APPROVE decrements inventory exactly once', stockAfterPay === stockBeforePay - 1,
    `${stockBeforePay} -> ${stockAfterPay}`);

  const paidQuery = await call('/api/owner/orders?status=PAID&customer=Smoke');
  must('paid order query succeeds', paidQuery.status === 200, statusDetail(paidQuery));
  expect('paid query contains the approved order', (paidQuery.body?.orders ?? []).some((order) => order.id === orderId));

  const replay = await call(`/api/owner/demo/orders/${encodeURIComponent(orderId)}/pay`, {
    method: 'POST',
    body: { outcome: 'APPROVE' },
  });
  must('APPROVE replay succeeds', replay.status === 200, statusDetail(replay));
  expect('APPROVE replay is a no-op', replay.body?.replayed === true
    && replay.body?.order?.paidAt === approved.body?.order?.paidAt);

  const menu = await call('/api/v1/menu');
  must('real menu proxy succeeds', menu.status === 200, statusDetail(menu));
  expect('real menu proxy returns items', (menu.body?.items ?? []).length >= 3);

  const paidQueue = await call('/api/v1/owner/orders?status=PAID');
  must('real owner paid-queue proxy succeeds', paidQueue.status === 200, statusDetail(paidQueue));
  expect('real paid queue has an orders array', Array.isArray(paidQueue.body?.orders));

  const activity = await call('/api/owner/activity');
  must('activity endpoint succeeds', activity.status === 200, statusDetail(activity));
  expect('activity records the earlier PATCH request id',
    (activity.body?.events ?? []).some((event) => event.requestId === patchedRequestId));

  const unknownItem = await call('/api/owner/catalog/does-not-exist', {
    method: 'PATCH',
    body: { priceMinor: 100 },
  });
  expect('unknown catalog item returns 404', unknownItem.status === 404, statusDetail(unknownItem));

  const negativeStock = await call('/api/owner/catalog/cappuccino', {
    method: 'PATCH',
    body: { availableStock: -1 },
  });
  expect('negative stock returns 400', negativeStock.status === 400, statusDetail(negativeStock));

  const unknownOrder = await call('/api/owner/demo/orders/does-not-exist/pay', {
    method: 'POST',
    body: { outcome: 'APPROVE' },
  });
  expect('unknown simulated order returns 404', unknownOrder.status === 404, statusDetail(unknownOrder));

  const restored = await call('/api/owner/catalog/cappuccino', {
    method: 'PATCH',
    body: {
      priceMinor: original.priceMinor,
      availableStock: original.availableStock,
      available: original.available,
    },
  });
  expect('catalog overlay restored after smoke', restored.status === 200
    && restored.body.priceMinor === original.priceMinor, statusDetail(restored));

  if (failures.length) {
    console.error(`\nOWNER API SMOKE FAILED — ${failures.length}/${checks} checks failed.`);
    process.exitCode = 1;
    return;
  }
  console.log(`\nOWNER API SMOKE OK — ${checks} checks, 9 simulated owner endpoints, 2 real proxies covered.`);
}

main().catch((error) => {
  console.error(`\nOWNER API SMOKE ABORTED — ${failures.length}/${checks} checks failed.`);
  console.error(error.message);
  process.exitCode = 1;
});
