import assert from 'node:assert/strict';

const BASE = (process.env.COFFEE_API_BASE ?? 'http://localhost:8080').replace(/\/+$/, '');
const SUFFIX = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;

let checks = 0;

function pass(label, detail = '') {
  checks += 1;
  console.log(`  PASS  ${label}${detail ? ` — ${detail}` : ''}`);
}

function fail(message) {
  console.error(`  FAIL  ${message}`);
  process.exitCode = 1;
}

async function request(method, path, { body, key } = {}) {
  const requestId = `smoke-${SUFFIX}-${checks + 1}`;
  const headers = { Accept: 'application/json', 'X-Request-Id': requestId };
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (key) {
    headers['Idempotency-Key'] = key;
  }

  const response = await fetch(`${BASE}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = text;
  }
  return { status: response.status, data, requestId };
}

function expectStatus(result, status, label) {
  assert.equal(
    result.status,
    status,
    `${label}: expected HTTP ${status}, got ${result.status} ${JSON.stringify(result.data)}`,
  );
  pass(label, `HTTP ${result.status} · ${result.requestId}`);
}

async function main() {
  console.log(`Customer API smoke check against ${BASE}`);

  // 1. GET /api/v1/menu
  const menuResult = await request('GET', '/api/v1/menu');
  expectStatus(menuResult, 200, 'GET /api/v1/menu');
  const menu = menuResult.data;
  assert.equal(menu.currency, 'USD');
  assert.ok(menu.items.length >= 3, 'menu must expose at least three items');

  const cappuccino = menu.items.find((item) => item.id === 'cappuccino');
  const croissant = menu.items.find((item) => item.id === 'croissant');
  const offer = menu.comboOffers.find((entry) => entry.active);
  assert.ok(cappuccino && croissant, 'expected cappuccino and croissant in the seeded menu');
  assert.ok(cappuccino.availableStock >= 1 && croissant.availableStock >= 1, 'stock too low to run smoke');
  assert.ok(offer, 'expected one active combo offer');
  pass('menu shape and active offer');

  const quantity = 1;
  const subtotal = cappuccino.priceMinor * quantity + croissant.priceMinor * quantity;
  const discount = Math.min(quantity, quantity)
    * Math.max(0, cappuccino.priceMinor + croissant.priceMinor - offer.bundlePriceMinor);
  const total = subtotal - discount;
  const createBody = {
    customerName: 'Demo Customer',
    items: [
      { itemId: cappuccino.id, quantity },
      { itemId: croissant.id, quantity },
    ],
  };
  const createKey = `demo-create-${SUFFIX}`;

  // 2. POST /api/v1/orders
  const created = await request('POST', '/api/v1/orders', { body: createBody, key: createKey });
  expectStatus(created, 201, 'POST /api/v1/orders');
  const order = created.data;
  assert.equal(order.status, 'PENDING_PAYMENT');
  assert.equal(order.subtotalMinor, subtotal);
  assert.equal(order.discountMinor, discount);
  assert.equal(order.totalMinor, total);
  assert.equal(order.lines.length, 2);
  pass('server-authoritative pricing', `${subtotal} - ${discount} = ${total}`);

  // 3. Same key + same payload must replay verbatim.
  const replay = await request('POST', '/api/v1/orders', { body: createBody, key: createKey });
  expectStatus(replay, 201, 'POST /api/v1/orders (idempotent replay)');
  assert.deepEqual(replay.data, order);
  pass('idempotent create replay', 'identical order body');

  // 4. GET /api/v1/orders/{id}
  const fetched = await request('GET', `/api/v1/orders/${order.id}`);
  expectStatus(fetched, 200, 'GET /api/v1/orders/{id}');
  assert.equal(fetched.data.id, order.id);
  assert.equal(fetched.data.status, 'PENDING_PAYMENT');
  pass('order state before payment');

  // 5. Receipt before payment must be rejected.
  const earlyReceipt = await request('GET', `/api/v1/orders/${order.id}/receipt`);
  expectStatus(earlyReceipt, 409, 'GET receipt before payment');
  assert.equal(earlyReceipt.data.code, 'ORDER_NOT_PAID');

  // Negative create paths.
  const missingKey = await request('POST', '/api/v1/orders', { body: createBody });
  expectStatus(missingKey, 400, 'POST create without Idempotency-Key');
  assert.equal(missingKey.data.code, 'VALIDATION_ERROR');

  const unsupported = await request('POST', '/api/v1/orders', {
    key: `demo-invalid-${SUFFIX}`,
    body: { customerName: 'Demo Customer', items: [{ itemId: 'latte', quantity: 1 }] },
  });
  expectStatus(unsupported, 422, 'POST create with unsupported item');
  assert.equal(unsupported.data.code, 'UNSUPPORTED_ITEM');

  const unknown = await request('GET', '/api/v1/orders/00000000-0000-0000-0000-000000000000');
  expectStatus(unknown, 404, 'GET unknown order');
  assert.equal(unknown.data.code, 'ORDER_NOT_FOUND');

  const payPath = `/api/v1/orders/${order.id}/payments/mock`;

  // 6. DECLINE keeps the order pending.
  const declined = await request('POST', payPath, {
    body: { outcome: 'DECLINE' },
    key: `demo-decline-${SUFFIX}`,
  });
  expectStatus(declined, 200, 'POST payment DECLINE');
  assert.equal(declined.data.outcome, 'DECLINED');
  assert.equal(declined.data.order.status, 'PENDING_PAYMENT');
  pass('DECLINE keeps order pending');

  // 7. APPROVE transitions to PAID.
  const approved = await request('POST', payPath, {
    body: { outcome: 'APPROVE' },
    key: `demo-approve-${SUFFIX}`,
  });
  expectStatus(approved, 200, 'POST payment APPROVE');
  assert.equal(approved.data.outcome, 'APPROVED');
  assert.equal(approved.data.order.status, 'PAID');
  assert.ok(approved.data.order.paidAt, 'paidAt must be set after APPROVE');
  const paidAt = approved.data.order.paidAt;
  const version = approved.data.order.version;
  pass('APPROVE marks order PAID', `paidAt ${paidAt}`);

  // 8. A different key after PAID is a harmless no-op.
  const lateRetry = await request('POST', payPath, {
    body: { outcome: 'APPROVE' },
    key: `demo-retry-${SUFFIX}`,
  });
  expectStatus(lateRetry, 200, 'POST payment retry with new key');
  assert.equal(lateRetry.data.outcome, 'APPROVED');
  assert.equal(lateRetry.data.order.paidAt, paidAt);
  assert.equal(lateRetry.data.order.version, version);
  pass('PAID is absorbing', `version stays ${version}`);

  // 9. GET /api/v1/orders/{id}/receipt
  const receipt = await request('GET', `/api/v1/orders/${order.id}/receipt`);
  expectStatus(receipt, 200, 'GET /api/v1/orders/{id}/receipt');
  assert.equal(receipt.data.orderNumber, order.orderNumber);
  assert.equal(receipt.data.subtotalMinor, subtotal);
  assert.equal(receipt.data.discountMinor, discount);
  assert.equal(receipt.data.totalMinor, total);
  assert.equal(receipt.data.paidAt, paidAt);
  assert.equal(receipt.data.lines.length, 2);
  for (const line of receipt.data.lines) {
    assert.ok(line.nameSnapshot, 'receipt line must expose nameSnapshot for the UI');
    assert.ok(Number.isInteger(line.unitPriceMinor), 'receipt line must expose unitPriceMinor');
    assert.ok(Number.isInteger(line.lineTotalMinor), 'receipt line must expose lineTotalMinor');
  }
  pass('receipt matches paid order and exposes line details',
    `${subtotal} - ${discount} = ${total}, 2 lines with nameSnapshot`);

  // 10. Round 2: the customer modifies the order. Reusing the CREATE key with a
  // different payload must fail; a fresh key creates a second, independently priced order.
  const modifiedBody = {
    customerName: 'Demo Customer',
    items: [
      { itemId: cappuccino.id, quantity: 2 },
      { itemId: croissant.id, quantity },
    ],
  };
  const reusedKey = await request('POST', '/api/v1/orders', { body: modifiedBody, key: createKey });
  expectStatus(reusedKey, 409, 'POST create reusing key with modified payload');
  assert.equal(reusedKey.data.code, 'IDEMPOTENCY_KEY_REUSED');
  pass('modified payload cannot reuse the CREATE key');

  const secondKey = `demo-create-r2-${SUFFIX}`;
  const second = await request('POST', '/api/v1/orders', { body: modifiedBody, key: secondKey });
  expectStatus(second, 201, 'POST /api/v1/orders (round 2)');
  const secondOrder = second.data;
  assert.notEqual(secondOrder.id, order.id, 'round 2 must create a different order');
  const subtotal2 = cappuccino.priceMinor * 2 + croissant.priceMinor;
  const discount2 = Math.min(2, quantity)
    * Math.max(0, cappuccino.priceMinor + croissant.priceMinor - offer.bundlePriceMinor);
  const total2 = subtotal2 - discount2;
  assert.equal(secondOrder.subtotalMinor, subtotal2);
  assert.equal(secondOrder.discountMinor, discount2);
  assert.equal(secondOrder.totalMinor, total2);
  pass('round 2 pricing after modification', `${subtotal2} - ${discount2} = ${total2}`);

  const approved2 = await request('POST', `/api/v1/orders/${secondOrder.id}/payments/mock`, {
    body: { outcome: 'APPROVE' },
    key: `demo-approve-r2-${SUFFIX}`,
  });
  expectStatus(approved2, 200, 'POST payment APPROVE (round 2)');
  assert.equal(approved2.data.order.status, 'PAID');

  const receipt2 = await request('GET', `/api/v1/orders/${secondOrder.id}/receipt`);
  expectStatus(receipt2, 200, 'GET receipt (round 2)');
  assert.equal(receipt2.data.totalMinor, total2);
  assert.equal(receipt2.data.lines.length, 2);
  pass('round 2 happy path', `${secondOrder.orderNumber} · ${total2}`);

  console.log(`\nCUSTOMER API SMOKE OK — ${checks} checks, 5 customer endpoints covered, 2 rounds.`);
}

main().catch((error) => {
  fail(error?.message ?? String(error));
  console.error(error?.stack ?? '');
  process.exitCode = 1;
});
