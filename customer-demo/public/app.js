const $ = (id) => document.getElementById(id);

const state = {
  menu: null,
  cart: new Map(),
  order: null,
  payment: null,
  receipt: null,
  createKey: newKey('demo-create'),
  payKey: newKey('demo-pay'),
  lastCreatePayload: null,
  round: 1,
  logs: [],
};

let errorTimer;

function newKey(prefix) {
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
}

function newRequestId() {
  const suffix = globalThis.crypto?.randomUUID
    ? globalThis.crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return `web-${suffix}`;
}

function money(minor, currency = 'USD') {
  try {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency })
      .format((minor ?? 0) / 100);
  } catch {
    return `${(minor ?? 0) / 100} ${currency}`;
  }
}

// The API uses integer minor units; show both the formatted value and the raw number
// so the demo makes the contract visible during an interview.
function moneyWithMinor(minor, currency = 'USD', negative = false) {
  if (minor === null || minor === undefined) {
    return '—';
  }
  return `${negative ? '−' : ''}${money(minor, currency)} · ${minor}`;
}

function lineName(line) {
  return line?.nameSnapshot ?? line?.name ?? line?.itemId ?? 'unknown item';
}

// Order payloads are compared by canonical shape so the replay button can tell
// "same key + same body" from "same key + modified body" before the request is sent.
function payloadSignature(payload) {
  return JSON.stringify({
    customerName: payload.customerName,
    items: [...payload.items]
      .map((item) => [item.itemId, item.quantity])
      .sort((a, b) => String(a[0]).localeCompare(String(b[0]))),
  });
}

function currentPayload() {
  return {
    customerName: $('customerName').value.trim(),
    items: [...state.cart].map(([itemId, quantity]) => ({ itemId, quantity })),
  };
}

function menuItem(id) {
  return state.menu?.items.find((item) => item.id === id);
}

function activeOffer() {
  return state.menu?.comboOffers.find((offer) => offer.active) ?? null;
}

function setBackendStatus(online) {
  const element = $('backendStatus');
  element.textContent = online ? 'API: online' : 'API: unreachable';
  element.className = `status-dot ${online ? 'status-ok' : 'status-bad'}`;
}

function showError(error) {
  const banner = $('errorBanner');
  const code = error?.code ?? 'ERROR';
  const message = error?.message ?? 'Unexpected client error';
  const status = error?.status ? `HTTP ${error.status}` : 'HTTP —';
  const requestId = error?.requestId ?? '—';
  banner.textContent = `${code} · ${message} (${status} · requestId ${requestId})`;
  banner.classList.remove('hidden');
  clearTimeout(errorTimer);
  errorTimer = setTimeout(() => banner.classList.add('hidden'), 9000);
}

function addLog(entry) {
  state.logs.unshift(entry);
  if (state.logs.length > 50) {
    state.logs.length = 50;
  }
  renderLog();
}

// A visible divider keeps round 1 and round 2 evidence apart in the activity panel.
function addRoundMarker(text) {
  state.logs.unshift({ marker: true, path: text });
  renderLog();
}

function updateLog() {
  renderLog();
}

function renderLog() {
  const container = $('apiLog');
  container.replaceChildren();

  if (state.logs.length === 0) {
    const empty = document.createElement('p');
    empty.className = 'muted';
    empty.textContent = 'Requests will appear here with their X-Request-Id.';
    container.append(empty);
    return;
  }

  for (const entry of state.logs) {
    if (entry.marker) {
      const marker = document.createElement('div');
      marker.className = 'log-marker';
      marker.textContent = entry.path;
      container.append(marker);
      continue;
    }

    const row = document.createElement('div');
    const status = String(entry.status);
    const level = status.startsWith('2') ? 's2xx'
      : status.startsWith('4') ? 's4xx'
        : status.startsWith('5') ? 's5xx' : '';
    row.className = `log-row ${level}`.trim();

    const method = document.createElement('span');
    method.className = 'method';
    method.textContent = entry.method;

    const path = document.createElement('span');
    path.className = 'path';
    path.textContent = entry.path;
    path.title = entry.path;

    const statusCell = document.createElement('span');
    statusCell.className = 'status';
    statusCell.textContent = entry.status;

    const duration = document.createElement('span');
    duration.className = 'duration';
    duration.textContent = `${entry.duration} ms`;

    const trace = document.createElement('span');
    trace.className = 'trace';
    trace.textContent = entry.requestId;
    trace.title = entry.requestId;

    const details = document.createElement('details');
    const summary = document.createElement('summary');
    summary.textContent = 'payload';
    const pre = document.createElement('pre');
    pre.textContent = JSON.stringify({
      request: { method: entry.method, path: entry.path, key: entry.key ?? null, body: entry.body ?? null },
      [entry.error ? 'error' : 'response']: entry.error
        ? { code: entry.error.code, message: entry.error.message, status: entry.error.status }
        : entry.response,
    }, null, 2);
    details.append(summary, pre);

    row.append(method, path, statusCell, duration, trace, details);
    container.append(row);
  }
}

async function api(path, { method = 'GET', body, key } = {}) {
  const requestId = newRequestId();
  const headers = { Accept: 'application/json', 'X-Request-Id': requestId };
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (key) {
    headers['Idempotency-Key'] = key;
  }

  const entry = {
    method,
    path,
    key: key ?? null,
    body: body ?? null,
    status: '…',
    duration: 0,
    requestId,
    response: null,
    error: null,
  };
  addLog(entry);

  const started = performance.now();
  try {
    const response = await fetch(path, {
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

    entry.status = response.status;
    entry.duration = Math.round(performance.now() - started);
    entry.response = data;
    updateLog(entry);

    if (!response.ok) {
      const error = new Error(data?.message ?? `HTTP ${response.status}`);
      error.code = data?.code ?? 'HTTP_ERROR';
      error.status = response.status;
      error.requestId = requestId;
      error.details = data?.details;
      throw error;
    }
    return { data, status: response.status, requestId };
  } catch (error) {
    if (entry.status === '…') {
      entry.status = 'ERR';
      entry.duration = Math.round(performance.now() - started);
      entry.error = { code: error?.code ?? 'NETWORK_ERROR', message: error?.message, status: error?.status };
      updateLog(entry);
    }
    error.requestId ??= requestId;
    error.status ??= 0;
    throw error;
  }
}

async function loadMenu() {
  try {
    const { data } = await api('/api/v1/menu');
    state.menu = data;
    setBackendStatus(true);
    renderMenu();
    renderCart();
  } catch (error) {
    setBackendStatus(false);
    showError(error);
    const list = $('menuList');
    list.replaceChildren();
    const message = document.createElement('p');
    message.className = 'muted';
    message.textContent = 'Menu unavailable. Start the coffee-shop backend and click Refresh.';
    list.append(message);
  }
}

function renderMenu() {
  const list = $('menuList');
  list.replaceChildren();

  const offer = activeOffer();
  const banner = $('offerBanner');
  if (offer) {
    const first = menuItem(offer.firstItemId)?.name ?? offer.firstItemId;
    const second = menuItem(offer.secondItemId)?.name ?? offer.secondItemId;
    banner.textContent = `${offer.name}: ${first} + ${second} bundle ${money(offer.bundlePriceMinor, state.menu.currency)}`;
    banner.classList.remove('hidden');
  } else {
    banner.classList.add('hidden');
  }

  const categoryNames = new Map((state.menu?.categories ?? []).map((category) => [category.id, category.name]));
  const grouped = new Map();
  for (const item of state.menu?.items ?? []) {
    if (!grouped.has(item.categoryId)) {
      grouped.set(item.categoryId, []);
    }
    grouped.get(item.categoryId).push(item);
  }

  for (const [categoryId, items] of grouped) {
    const title = document.createElement('div');
    title.className = 'category-title';
    title.textContent = categoryNames.get(categoryId) ?? categoryId;
    list.append(title);

    for (const item of items) {
      const card = document.createElement('div');
      card.className = 'menu-item';

      const info = document.createElement('div');
      const name = document.createElement('strong');
      name.textContent = item.name;
      const meta = document.createElement('div');
      meta.className = 'meta';
      meta.textContent = item.available
        ? `${item.availableStock} in stock · ${item.id}`
        : 'Not sellable';
      info.append(name, meta);

      const price = document.createElement('span');
      price.className = 'price';
      price.textContent = money(item.priceMinor, item.currency);

      const add = document.createElement('button');
      add.type = 'button';
      add.className = 'tiny';
      add.textContent = 'Add';
      add.disabled = !item.available || item.availableStock === 0;
      add.addEventListener('click', () => addToCart(item));

      card.append(info, price, add);
      list.append(card);
    }
  }
}

function addToCart(item) {
  const current = state.cart.get(item.id) ?? 0;
  if (current >= item.availableStock || current >= 20) {
    showError({ code: 'CART_LIMIT', message: `No more ${item.name} can be added.` });
    return;
  }
  state.cart.set(item.id, current + 1);
  renderCart();
}

function estimate() {
  const quantity = (id) => state.cart.get(id) ?? 0;
  const price = (id) => menuItem(id)?.priceMinor ?? 0;
  let subtotal = 0;
  for (const [id, count] of state.cart) {
    subtotal += price(id) * count;
  }

  let discount = 0;
  const offer = activeOffer();
  if (offer) {
    const pairs = Math.min(quantity(offer.firstItemId), quantity(offer.secondItemId));
    discount = pairs * Math.max(0, price(offer.firstItemId) + price(offer.secondItemId) - offer.bundlePriceMinor);
  }
  return { subtotal, discount, total: subtotal - discount };
}

function renderCart() {
  const lines = $('cartLines');
  lines.replaceChildren();

  if (state.cart.size === 0) {
    const empty = document.createElement('p');
    empty.className = 'muted';
    empty.textContent = 'Your cart is empty.';
    lines.append(empty);
  }

  for (const [id, quantity] of state.cart) {
    const item = menuItem(id);
    const row = document.createElement('div');
    row.className = 'cart-line';

    const name = document.createElement('span');
    name.textContent = item?.name ?? id;

    const control = document.createElement('span');
    control.className = 'qty-control';

    const minus = document.createElement('button');
    minus.type = 'button';
    minus.className = 'tiny ghost';
    minus.textContent = '-';
    minus.setAttribute('aria-label', `Remove one ${item?.name ?? id}`);
    minus.addEventListener('click', () => {
      if (quantity <= 1) {
        state.cart.delete(id);
      } else {
        state.cart.set(id, quantity - 1);
      }
      renderCart();
    });

    const count = document.createElement('strong');
    count.textContent = String(quantity);

    const plus = document.createElement('button');
    plus.type = 'button';
    plus.className = 'tiny ghost';
    plus.textContent = '+';
    plus.setAttribute('aria-label', `Add one ${item?.name ?? id}`);
    plus.addEventListener('click', () => addToCart(item));

    control.append(minus, count, plus);
    row.append(name, control);
    lines.append(row);
  }

  const count = [...state.cart.values()].reduce((sum, quantity) => sum + quantity, 0);
  $('cartCount').textContent = `${count} item${count === 1 ? '' : 's'}`;

  const totals = estimate();
  const currency = state.menu?.currency ?? 'USD';
  $('estimateTotal').textContent = state.cart.size === 0
    ? '—'
    : `${money(totals.total, currency)} (−${money(totals.discount, currency)})`;

  const canCreate = state.cart.size > 0
    && $('customerName').value.trim().length > 0
    && state.order === null;
  $('createOrder').disabled = !canCreate;

  const replay = $('replayCreate');
  replay.disabled = state.order === null;
  if (state.order && state.lastCreatePayload) {
    const changed = payloadSignature(currentPayload()) !== state.lastCreatePayload;
    replay.textContent = changed ? 'Reuse key (expect 409)' : 'Replay same key';
    $('replayHint').textContent = changed
      ? 'Cart differs from the placed order — reusing the CREATE key must fail with IDEMPOTENCY_KEY_REUSED.'
      : 'Same key + same payload replays the identical order. A different payload with the same key returns 409.';
  } else {
    replay.textContent = 'Replay same key';
    $('replayHint').textContent = 'Same key + same payload replays the identical order. A different payload with the same key returns 409.';
  }
}

function renderOrderLines(container, lines, currency) {
  container.replaceChildren();
  for (const line of lines ?? []) {
    const row = document.createElement('div');
    row.className = 'order-line';
    const left = document.createElement('span');
    left.textContent = `${lineName(line)} × ${line.quantity}`;
    const right = document.createElement('strong');
    right.textContent = `${money(line.lineTotalMinor, currency)} · ${money(line.unitPriceMinor, currency)} each`;
    row.append(left, right);
    container.append(row);
  }
}

function renderOrder() {
  const empty = $('orderEmpty');
  const details = $('orderDetails');
  const pill = $('orderStatus');

  if (!state.order) {
    empty.classList.remove('hidden');
    details.classList.add('hidden');
    pill.classList.add('hidden');
    $('payApprove').disabled = true;
    $('payDecline').disabled = true;
    $('refreshOrder').disabled = true;
    $('cloneOrder').disabled = true;
    $('getReceipt').disabled = true;
    return;
  }

  empty.classList.add('hidden');
  details.classList.remove('hidden');
  pill.classList.remove('hidden');

  const paid = state.order.status === 'PAID';
  pill.textContent = state.order.status;
  pill.className = `status-pill ${paid ? 'paid' : 'pending'}`;

  $('orderNumber').textContent = state.order.orderNumber;
  $('orderId').textContent = state.order.id;
  $('orderSubtotal').textContent = moneyWithMinor(state.order.subtotalMinor, state.order.currency);
  $('orderDiscount').textContent = moneyWithMinor(state.order.discountMinor, state.order.currency, true);
  $('orderTotal').textContent = moneyWithMinor(state.order.totalMinor, state.order.currency);
  renderOrderLines($('orderLines'), state.order.lines, state.order.currency);
  $('immutableNote').textContent = paid
    ? 'PAID is terminal: lines stay frozen. Clone into the cart to place a corrected order.'
    : 'Order lines are frozen at creation. To change quantities, clone them into the cart and place a new order.';
  $('payResult').textContent = state.payment
    ? `${state.payment.outcome} · requestId ${state.payment.requestId}`
    : '';

  $('payApprove').textContent = paid ? 'Retry APPROVE (new key)' : 'Pay · APPROVE';
  $('payApprove').disabled = false;
  $('payDecline').disabled = false;
  $('refreshOrder').disabled = false;
  $('cloneOrder').disabled = false;
  $('getReceipt').disabled = false;
}

function renderReceipt() {
  const empty = $('receiptEmpty');
  const details = $('receiptDetails');

  if (!state.receipt) {
    empty.classList.remove('hidden');
    details.classList.add('hidden');
    details.replaceChildren();
    return;
  }

  empty.classList.add('hidden');
  details.classList.remove('hidden');
  details.replaceChildren();

  const grid = document.createElement('div');
  grid.className = 'receipt-grid';
  const fields = [
    ['Order', state.receipt.orderNumber],
    ['Customer', state.receipt.customerName],
    ['Subtotal', moneyWithMinor(state.receipt.subtotalMinor, state.receipt.currency)],
    ['Discount', moneyWithMinor(state.receipt.discountMinor, state.receipt.currency, true)],
    ['Total', moneyWithMinor(state.receipt.totalMinor, state.receipt.currency)],
    ['Paid at', state.receipt.paidAt],
  ];
  for (const [label, value] of fields) {
    const cell = document.createElement('div');
    const labelElement = document.createElement('span');
    labelElement.className = 'label';
    labelElement.textContent = label;
    const strong = document.createElement('strong');
    strong.textContent = value;
    cell.append(labelElement, strong);
    grid.append(cell);
  }

  const lines = document.createElement('div');
  lines.className = 'order-lines';
  renderOrderLines(lines, state.receipt.lines, state.receipt.currency);

  details.append(grid, lines);
}

async function placeOrder(replay) {
  const customerName = $('customerName').value.trim();
  const items = [...state.cart].map(([itemId, quantity]) => ({ itemId, quantity }));
  const key = $('createKey').value.trim();
  if (!customerName || items.length === 0) {
    showError({ code: 'CART_EMPTY', message: 'Enter a customer name and add at least one item.' });
    return;
  }
  if (!key) {
    showError({ code: 'VALIDATION_ERROR', message: 'Set an Idempotency-Key before placing the order.' });
    return;
  }
  state.createKey = key;
  const body = { customerName, items };

  try {
    const result = await api('/api/v1/orders', {
      method: 'POST',
      key,
      body,
    });
    state.order = result.data;
    state.lastCreatePayload = payloadSignature(body);
    state.payment = null;
    state.receipt = null;
    if (!replay) {
      state.payKey = newKey('demo-pay');
    }
    renderOrder();
    renderReceipt();
    renderCart();
  } catch (error) {
    showError(error);
  }
}

async function pay(outcome) {
  const key = $('payKey').value.trim();
  if (!key) {
    showError({ code: 'VALIDATION_ERROR', message: 'Set an Idempotency-Key before paying.' });
    return;
  }
  state.payKey = key;
  try {
    const orderId = encodeURIComponent(state.order.id);
    const result = await api(`/api/v1/orders/${orderId}/payments/mock`, {
      method: 'POST',
      key,
      body: { outcome },
    });
    state.payment = { ...result.data, requestId: result.requestId };
    state.order = result.data.order;
    state.payKey = newKey('demo-pay-retry');
    $('payKey').value = state.payKey;
    renderOrder();
  } catch (error) {
    showError(error);
  }
}

async function refreshOrder() {
  try {
    const orderId = encodeURIComponent(state.order.id);
    const { data } = await api(`/api/v1/orders/${orderId}`);
    state.order = data;
    renderOrder();
  } catch (error) {
    showError(error);
  }
}

async function getReceipt() {
  try {
    const orderId = encodeURIComponent(state.order.id);
    const { data } = await api(`/api/v1/orders/${orderId}/receipt`);
    state.receipt = data;
    renderReceipt();
  } catch (error) {
    showError(error);
  }
}

// Orders are immutable in the backend. A "modified order" is therefore a new order:
// clone the frozen lines into the cart, rotate both keys, and keep the old log evidence.
function startNewRound(clone) {
  if (clone && state.order) {
    if (state.order.customerName) {
      $('customerName').value = state.order.customerName;
    }
    state.cart = new Map(state.order.lines.map((line) => [line.itemId, line.quantity]));
  }

  state.round += 1;
  state.order = null;
  state.payment = null;
  state.receipt = null;
  state.lastCreatePayload = null;
  state.createKey = newKey(`demo-create-r${state.round}`);
  state.payKey = newKey(`demo-pay-r${state.round}`);
  $('createKey').value = state.createKey;
  $('payKey').value = state.payKey;
  $('roundBadge').textContent = `Round ${state.round}`;
  addRoundMarker(`Round ${state.round} — ${clone ? 'cloned previous lines into cart' : 'fresh keys, cart unchanged'}`);

  renderCart();
  renderOrder();
  renderReceipt();
  loadMenu();
}

$('refreshMenu').addEventListener('click', loadMenu);
$('customerName').addEventListener('input', renderCart);
$('createKey').addEventListener('input', (event) => { state.createKey = event.target.value; });
$('payKey').addEventListener('input', (event) => { state.payKey = event.target.value; });
$('createOrder').addEventListener('click', () => placeOrder(false));
$('replayCreate').addEventListener('click', () => placeOrder(true));
$('newRound').addEventListener('click', () => startNewRound(false));
$('cloneOrder').addEventListener('click', () => startNewRound(true));
$('payApprove').addEventListener('click', () => pay('APPROVE'));
$('payDecline').addEventListener('click', () => pay('DECLINE'));
$('refreshOrder').addEventListener('click', refreshOrder);
$('getReceipt').addEventListener('click', getReceipt);
$('clearLog').addEventListener('click', () => {
  state.logs = [];
  renderLog();
});

$('demoOrigin').textContent = window.location.origin;
$('roundBadge').textContent = `Round ${state.round}`;
$('createKey').value = state.createKey;
$('payKey').value = state.payKey;
renderCart();
renderOrder();
renderReceipt();
renderLog();
loadMenu();
