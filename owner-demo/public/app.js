const state = {
  catalog: null,
  orders: [],
  selectedOrder: null,
  activity: [],
  session: null,
  paidQueueCount: null,
};

const $ = (selector) => document.querySelector(selector);

function credentials() {
  return {
    username: $('#ownerUser').value.trim(),
    password: $('#ownerPass').value,
  };
}

function authHeader() {
  const { username, password } = credentials();
  return `Basic ${btoa(`${username}:${password}`)}`;
}

function requestId() {
  const random = globalThis.crypto?.randomUUID?.()
    ?? `${Date.now().toString(16)}-${Math.random().toString(16).slice(2)}`;
  return `web-${random}`;
}

function showError(message) {
  const banner = $('#globalError');
  banner.textContent = message;
  banner.hidden = false;
}

function clearError() {
  $('#globalError').hidden = true;
}

async function api(path, options = {}) {
  const id = requestId();
  const headers = {
    authorization: authHeader(),
    'x-request-id': id,
    ...(options.headers ?? {}),
  };
  const init = { ...options, headers };
  if (options.body !== undefined && !headers['content-type']) {
    headers['content-type'] = 'application/json';
    init.body = JSON.stringify(options.body);
  }

  const response = await fetch(path, init);
  const text = await response.text();
  const data = text ? JSON.parse(text) : null;
  const source = path.startsWith('/api/v1/') ? 'upstream' : 'local';
  state.activity.unshift({
    at: new Date().toISOString(),
    requestId: id,
    method: options.method ?? 'GET',
    path,
    status: response.status,
    source,
    durationMs: 0,
    outcome: response.ok ? 'ok' : 'error',
  });
  state.activity = state.activity.slice(0, 100);

  if (!response.ok) {
    const message = data?.message ?? `HTTP ${response.status}`;
    throw new Error(`${data?.code ?? 'ERROR'}: ${message}`);
  }
  clearError();
  return data;
}

function money(minor, currency) {
  if (typeof minor !== 'number') return '—';
  try {
    return new Intl.NumberFormat('en-US', { style: 'currency', currency: currency ?? 'USD' })
      .format(minor / 100);
  } catch {
    return `${minor} ${currency ?? ''}`.trim();
  }
}

function time(value) {
  if (!value) return '—';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString();
}

function statusPill(status) {
  const cls = status === 'PAID' ? 'PAID' : 'PENDING_PAYMENT';
  return `<span class="status ${cls}">${escapeHtml(status)}</span>`;
}

function sourceBadge(source) {
  return `<span class="source ${escapeHtml(source ?? '')}">${escapeHtml(source ?? 'local')}</span>`;
}

function escapeHtml(value) {
  return String(value ?? '')
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');
}

// ---------- rendering ----------

function renderStats() {
  const session = state.session;
  const backendOnline = Boolean(session && session.catalogSource !== 'fallback');
  $('#statBackend').textContent = backendOnline ? 'reachable' : 'fallback / offline';
  $('#statBackend').className = backendOnline ? 'badge ok' : 'badge warn';
  $('#statCatalogSource').textContent = session?.catalogSource ?? '—';
  $('#statDemoOrders').textContent = String(session?.demoOrderCount ?? '—');
  $('#statPaidQueue').textContent = state.paidQueueCount === null
    ? 'unavailable'
    : `${state.paidQueueCount} order${state.paidQueueCount === 1 ? '' : 's'}`;
}

function renderCatalog() {
  const catalog = state.catalog;
  if (!catalog) return;
  const tbody = $('#catalogTableBody');
  tbody.innerHTML = catalog.items.map((item) => `
    <tr data-item-id="${escapeHtml(item.id)}">
      <td><strong>${escapeHtml(item.name)}</strong><br /><span class="mono">${escapeHtml(item.id)}</span></td>
      <td><input type="number" min="0" step="1" data-field="priceMinor" value="${item.priceMinor}" /></td>
      <td><input type="number" min="0" step="1" data-field="availableStock" value="${item.availableStock}" /></td>
      <td><input type="checkbox" data-field="available" ${item.available ? 'checked' : ''} /></td>
      <td>v${item.version}${item.modifiedLocally ? ' *' : ''}</td>
      <td>
        <button class="btn small primary save-item">Save</button>
        <button class="btn small restock-item" title="Add 5 units">+5</button>
      </td>
    </tr>
  `).join('');

  $('#offerList').innerHTML = catalog.comboOffers.length
    ? catalog.comboOffers.map((offer) => `<li>${escapeHtml(offer.name)} — ${escapeHtml(offer.firstItemId)} + ${escapeHtml(offer.secondItemId)} @ ${money(offer.bundlePriceMinor, catalog.currency)}</li>`).join('')
    : '<li>No active offer</li>';

  renderDemoOrderInputs();
}

function renderDemoOrderInputs() {
  const host = $('#demoOrderItems');
  if (!state.catalog) return;
  host.innerHTML = state.catalog.items.map((item) => `
    <label>${escapeHtml(item.name)}
      <input type="number" min="0" max="20" step="1" value="0" data-demo-item="${escapeHtml(item.id)}" />
    </label>
  `).join('');
}

function renderOrders() {
  const tbody = $('#orderTableBody');
  if (!state.orders.length) {
    tbody.innerHTML = '<tr><td colspan="5" class="empty">No orders match these filters.</td></tr>';
    return;
  }
  tbody.innerHTML = state.orders.map((order) => `
    <tr data-order-id="${escapeHtml(order.id)}">
      <td><strong>${escapeHtml(order.orderNumber)}</strong></td>
      <td>${escapeHtml(order.customerName)}</td>
      <td>${statusPill(order.status)}</td>
      <td>${money(order.totalMinor, order.currency)}</td>
      <td>${sourceBadge(order.source)}</td>
    </tr>
  `).join('');
}

function renderDetail() {
  const panel = $('#detailPanel');
  const order = state.selectedOrder;
  if (!order) {
    panel.hidden = true;
    return;
  }
  panel.hidden = false;
  $('#detailTitle').textContent = `Order ${order.orderNumber}`;
  $('#detailContent').innerHTML = `
    <dl>
      <dt>ID</dt><dd class="mono">${escapeHtml(order.id)}</dd>
      <dt>Customer</dt><dd>${escapeHtml(order.customerName)}</dd>
      <dt>Status</dt><dd>${statusPill(order.status)}</dd>
      <dt>Total</dt><dd>${money(order.totalMinor, order.currency)}</dd>
      <dt>Subtotal / discount</dt><dd>${money(order.subtotalMinor, order.currency)} / ${money(order.discountMinor, order.currency)}</dd>
      <dt>Created</dt><dd>${time(order.createdAt)}</dd>
      <dt>Paid at</dt><dd>${time(order.paidAt)}</dd>
      <dt>Source</dt><dd>${sourceBadge(order.source)}</dd>
      <dt>Version</dt><dd>${order.version ?? 0}</dd>
    </dl>
    <table class="data-table">
      <thead><tr><th>Item</th><th>Unit</th><th>Qty</th><th>Line</th></tr></thead>
      <tbody>
        ${(order.lines ?? []).map((line) => `
          <tr>
            <td>${escapeHtml(line.name)} <span class="mono">${escapeHtml(line.itemId)}</span></td>
            <td>${money(line.unitPriceMinor, order.currency)}</td>
            <td>${line.quantity}</td>
            <td>${money(line.lineTotalMinor, order.currency)}</td>
          </tr>
        `).join('')}
      </tbody>
    </table>
  `;

  const actions = $('#detailActions');
  if (order.source === 'simulated' && order.status === 'PENDING_PAYMENT') {
    actions.innerHTML = `
      <button class="btn primary" id="approveDemoBtn">Mark paid (demo)</button>
      <button class="btn danger" id="declineDemoBtn">Decline (demo)</button>
    `;
    $('#approveDemoBtn').addEventListener('click', () => payDemoOrder('APPROVE'));
    $('#declineDemoBtn').addEventListener('click', () => payDemoOrder('DECLINE'));
  } else if (order.source === 'simulated' && order.status === 'PAID') {
    actions.innerHTML = '<button class="btn ghost" id="replayDemoBtn">Retry APPROVE (demo)</button>';
    $('#replayDemoBtn').addEventListener('click', () => payDemoOrder('APPROVE'));
  } else {
    actions.innerHTML = '<span class="hint">Upstream orders are read-only in this console.</span>';
  }
}

function renderActivity() {
  const host = $('#activityList');
  if (!state.activity.length) {
    host.innerHTML = '<div class="empty">No API calls yet.</div>';
    return;
  }
  host.innerHTML = state.activity.slice(0, 60).map((event) => {
    const bucket = String(event.status).startsWith('2') ? 's2'
      : String(event.status).startsWith('4') ? 's4' : 's5';
    return `
      <div class="activity-item">
        <span class="method">${escapeHtml(event.method)}</span>
        <span class="path">${escapeHtml(event.path)}</span>
        <span class="status ${bucket}">${event.status}</span>
        <span class="meta">${escapeHtml(event.requestId)} · ${escapeHtml(event.source)}${event.durationMs ? ` · ${event.durationMs}ms` : ''}</span>
      </div>
    `;
  }).join('');
}

// ---------- data loading ----------

async function refreshSession() {
  state.session = await api('/api/owner/session');
  $('#authBadge').textContent = `authenticated as ${state.session.username}`;
  $('#authBadge').className = 'badge ok';
}

async function refreshCatalog() {
  state.catalog = await api('/api/owner/catalog');
  renderCatalog();
}

function currentFilters() {
  const params = new URLSearchParams();
  params.set('status', $('#orderStatusFilter').value);
  const customer = $('#orderCustomerFilter').value.trim();
  const orderNumber = $('#orderNumberFilter').value.trim();
  if (customer) params.set('customer', customer);
  if (orderNumber) params.set('orderNumber', orderNumber);
  return params.toString();
}

async function refreshOrders() {
  const data = await api(`/api/owner/orders?${currentFilters()}`);
  state.orders = data.orders;
  if (state.selectedOrder) {
    state.selectedOrder = data.orders.find((order) => order.id === state.selectedOrder.id) ?? null;
  }
  renderOrders();
  renderDetail();
}

async function refreshPaidQueueCount() {
  try {
    const data = await api('/api/v1/owner/orders?status=PAID');
    state.paidQueueCount = data.orders?.length ?? 0;
  } catch {
    state.paidQueueCount = null;
  }
}

async function refreshActivity() {
  try {
    const data = await api('/api/owner/activity');
    const serverEvents = data.events ?? [];
    const seen = new Set(state.activity.map((event) => event.requestId));
    state.activity = [...serverEvents, ...state.activity.filter((event) => !seen.has(event.requestId))]
      .slice(0, 100);
  } catch {
    // The local list is still useful if the activity endpoint fails.
  }
  renderActivity();
}

async function refreshAll() {
  try {
    await refreshSession();
    await refreshCatalog();
    await refreshOrders();
    await refreshPaidQueueCount();
    await refreshActivity();
    renderStats();
  } catch (error) {
    showError(error.message);
  }
}

// ---------- actions ----------

async function patchItem(row, patch) {
  const itemId = row.dataset.itemId;
  try {
    await api(`/api/owner/catalog/${encodeURIComponent(itemId)}`, {
      method: 'PATCH',
      body: patch,
    });
    await refreshAll();
  } catch (error) {
    showError(error.message);
  }
}

async function adjustStock(row, delta) {
  const itemId = row.dataset.itemId;
  try {
    await api(`/api/owner/catalog/${encodeURIComponent(itemId)}/stock`, {
      method: 'POST',
      body: { delta, reason: 'owner console restock' },
    });
    await refreshAll();
  } catch (error) {
    showError(error.message);
  }
}

async function payDemoOrder(outcome) {
  const order = state.selectedOrder;
  if (!order) return;
  try {
    await api(`/api/owner/demo/orders/${encodeURIComponent(order.id)}/pay`, {
      method: 'POST',
      body: { outcome },
    });
    await refreshAll();
  } catch (error) {
    showError(error.message);
  }
}

async function createDemoOrder(event) {
  event.preventDefault();
  const items = [...document.querySelectorAll('[data-demo-item]')]
    .map((input) => ({ itemId: input.dataset.demoItem, quantity: Number(input.value) }))
    .filter((line) => line.quantity > 0);
  if (!items.length) {
    showError('Set at least one quantity greater than zero.');
    return;
  }
  try {
    const order = await api('/api/owner/demo/orders', {
      method: 'POST',
      body: { customerName: $('#demoCustomer').value.trim(), items },
    });
    state.selectedOrder = order;
    await refreshAll();
    renderDetail();
  } catch (error) {
    showError(error.message);
  }
}

// ---------- wiring ----------

$('#connectBtn').addEventListener('click', refreshAll);
$('#refreshCatalogBtn').addEventListener('click', refreshCatalog);
$('#refreshOrdersBtn').addEventListener('click', refreshOrders);
$('#refreshActivityBtn').addEventListener('click', refreshActivity);
$('#orderSearchBtn').addEventListener('click', refreshOrders);
$('#closeDetailBtn').addEventListener('click', () => {
  state.selectedOrder = null;
  renderDetail();
});
$('#demoOrderForm').addEventListener('submit', createDemoOrder);

$('#catalogTableBody').addEventListener('click', (event) => {
  const row = event.target.closest('tr[data-item-id]');
  if (!row) return;
  if (event.target.closest('.save-item')) {
    const priceMinor = Number(row.querySelector('[data-field="priceMinor"]').value);
    const availableStock = Number(row.querySelector('[data-field="availableStock"]').value);
    const available = row.querySelector('[data-field="available"]').checked;
    patchItem(row, { priceMinor, availableStock, available });
  } else if (event.target.closest('.restock-item')) {
    adjustStock(row, 5);
  }
});

$('#orderTableBody').addEventListener('click', (event) => {
  const row = event.target.closest('tr[data-order-id]');
  if (!row) return;
  state.selectedOrder = state.orders.find((order) => order.id === row.dataset.orderId) ?? null;
  renderDetail();
});

refreshAll();
