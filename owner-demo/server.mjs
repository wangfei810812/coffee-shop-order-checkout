import http from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { randomUUID, timingSafeEqual } from 'node:crypto';

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC_ROOT = path.join(ROOT, 'public');

const PORT = Number(process.env.DEMO_PORT ?? 3001);
const API_BASE = (process.env.COFFEE_API_BASE ?? 'http://localhost:8080').replace(/\/+$/, '');
const OWNER_USER = process.env.OWNER_USER ?? 'owner';
const OWNER_PASSWORD = process.env.OWNER_PASSWORD ?? 'demo-pass-2026';
const MAX_ACTIVITY = 100;

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
};

const activity = [];
let catalogState;
let demoOrders = [];
let demoOrderSeq = 9001;

// ---------- small utilities ----------

function nowIso() {
  return new Date().toISOString();
}

function sanitize(value, max = 120) {
  return String(value ?? '')
    .replace(/[\r\n\t]+/g, ' ')
    .trim()
    .slice(0, max);
}

function log(level, message, fields = {}) {
  const suffix = Object.entries(fields)
    .filter(([, value]) => value !== undefined && value !== null && value !== '')
    .map(([key, value]) => `${key}=${sanitize(value)}`)
    .join(' ');
  console.log(`${nowIso()} ${level} [owner-demo] ${message}${suffix ? ` ${suffix}` : ''}`);
}

function requestIdFrom(request) {
  const incoming = request.headers['x-request-id'];
  if (typeof incoming === 'string' && /^[A-Za-z0-9._:-]{1,128}$/.test(incoming)) {
    return incoming;
  }
  return `web-${randomUUID()}`;
}

function recordActivity(event) {
  activity.unshift({
    at: nowIso(),
    requestId: event.requestId,
    method: event.method,
    path: event.path,
    status: event.status,
    source: event.source,
    durationMs: event.durationMs ?? 0,
    outcome: event.outcome ?? '',
  });
  if (activity.length > MAX_ACTIVITY) {
    activity.length = MAX_ACTIVITY;
  }
}

function sendJson(response, status, body, requestId, extraHeaders = {}) {
  const payload = JSON.stringify(body);
  response.statusCode = status;
  response.setHeader('content-type', 'application/json; charset=utf-8');
  response.setHeader('x-request-id', requestId);
  Object.entries(extraHeaders).forEach(([key, value]) => response.setHeader(key, value));
  response.end(payload);
}

function sendError(response, status, code, message, requestId, details = {}, extraHeaders = {}) {
  sendJson(response, status, {
    code,
    message,
    ...(Object.keys(details).length ? { details } : {}),
  }, requestId, extraHeaders);
}

function httpError(status, code, message, details = {}) {
  const error = new Error(message);
  error.status = status;
  error.code = code;
  error.details = details;
  return error;
}

async function readBody(request) {
  const chunks = [];
  for await (const chunk of request) {
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readJson(request) {
  const raw = await readBody(request);
  if (raw.length === 0) {
    return {};
  }
  try {
    return JSON.parse(raw.toString('utf8'));
  } catch {
    throw httpError(400, 'VALIDATION_ERROR', 'Request body must be valid JSON.');
  }
}

function parseJsonSafely(text) {
  try {
    return JSON.parse(text);
  } catch {
    return { code: 'DEMO_UPSTREAM_ERROR', message: text.slice(0, 300) };
  }
}

function safeEqual(left, right) {
  const a = Buffer.from(String(left ?? ''));
  const b = Buffer.from(String(right ?? ''));
  return a.length === b.length && timingSafeEqual(a, b);
}

function decodeBasic(header) {
  if (typeof header !== 'string' || !header.startsWith('Basic ')) {
    return null;
  }
  try {
    const decoded = Buffer.from(header.slice(6), 'base64').toString('utf8');
    const colon = decoded.indexOf(':');
    if (colon <= 0) {
      return null;
    }
    return { username: decoded.slice(0, colon), password: decoded.slice(colon + 1) };
  } catch {
    return null;
  }
}

function requireOwner(request, response, requestId) {
  const credentials = decodeBasic(request.headers.authorization);
  if (!credentials || !safeEqual(credentials.username, OWNER_USER)
      || !safeEqual(credentials.password, OWNER_PASSWORD)) {
    sendError(response, 401, 'UNAUTHORIZED', 'Owner authentication required.', requestId, {}, {
      'www-authenticate': 'Basic realm="owner-demo"',
    });
    return false;
  }
  return true;
}

// ---------- static files ----------

async function serveStatic(response, pathname) {
  let relative = decodeURIComponent(pathname);
  if (relative === '' || relative === '/') {
    relative = '/index.html';
  }
  const filePath = path.resolve(PUBLIC_ROOT, `.${relative}`);
  if (filePath !== PUBLIC_ROOT && !filePath.startsWith(`${PUBLIC_ROOT}${path.sep}`)) {
    response.statusCode = 403;
    response.setHeader('content-type', 'text/plain; charset=utf-8');
    response.end('Forbidden');
    return;
  }

  try {
    const data = await fs.readFile(filePath);
    response.statusCode = 200;
    response.setHeader('content-type', MIME[path.extname(filePath).toLowerCase()] ?? 'application/octet-stream');
    response.end(data);
  } catch (error) {
    const missing = error?.code === 'ENOENT';
    response.statusCode = missing ? 404 : 500;
    response.setHeader('content-type', 'text/plain; charset=utf-8');
    response.end(missing ? 'Not found' : 'Server error');
    if (!missing) {
      log('ERROR', 'static_file_failed', { path: relative, error: error?.message });
    }
  }
}

// ---------- catalogue state ----------

function fallbackCatalog() {
  return {
    source: 'fallback',
    currency: 'USD',
    categories: [
      { id: 'beverages', name: 'Beverages' },
      { id: 'bakery', name: 'Bakery' },
    ],
    items: [
      { id: 'cappuccino', categoryId: 'beverages', name: 'Cappuccino', priceMinor: 450, currency: 'USD', availableStock: 10, available: true },
      { id: 'croissant', categoryId: 'bakery', name: 'Croissant', priceMinor: 350, currency: 'USD', availableStock: 8, available: true },
      { id: 'cookie', categoryId: 'bakery', name: 'Cookie', priceMinor: 250, currency: 'USD', availableStock: 12, available: true },
    ].map(withDemoMetadata),
    comboOffers: [
      { id: 'coffee-pastry', name: 'Coffee and pastry', firstItemId: 'cappuccino', secondItemId: 'croissant', bundlePriceMinor: 700, active: true },
    ],
  };
}

function withDemoMetadata(item) {
  return {
    ...item,
    version: 0,
    updatedAt: null,
    lastChange: null,
    modifiedLocally: false,
  };
}

async function loadCatalog() {
  try {
    const response = await fetch(`${API_BASE}/api/v1/menu`);
    if (!response.ok) {
      throw new Error(`upstream status ${response.status}`);
    }
    const menu = await response.json();
    catalogState = {
      source: 'upstream',
      currency: menu.currency ?? 'USD',
      categories: menu.categories ?? [],
      items: (menu.items ?? []).map(withDemoMetadata),
      comboOffers: menu.comboOffers ?? [],
    };
    log('INFO', 'catalog_loaded', { source: 'upstream', items: catalogState.items.length, apiBase: API_BASE });
  } catch (error) {
    catalogState = fallbackCatalog();
    log('WARN', 'catalog_loaded', {
      source: 'fallback',
      items: catalogState.items.length,
      error: sanitize(error?.message),
    });
  }
}

function findItem(itemId) {
  return catalogState.items.find((item) => item.id === itemId);
}

function priceOrder(inputs) {
  const byId = new Map(catalogState.items.map((item) => [item.id, item]));
  const lines = [];
  let subtotal = 0;

  for (const input of inputs) {
    const item = byId.get(input.itemId);
    const lineTotal = item.priceMinor * input.quantity;
    subtotal += lineTotal;
    lines.push({
      itemId: item.id,
      name: item.name,
      unitPriceMinor: item.priceMinor,
      quantity: input.quantity,
      lineTotalMinor: lineTotal,
    });
  }

  let discount = 0;
  const offer = catalogState.comboOffers.find((candidate) => candidate.active
    && byId.has(candidate.firstItemId) && byId.has(candidate.secondItemId));
  if (offer) {
    const first = inputs.find((input) => input.itemId === offer.firstItemId);
    const second = inputs.find((input) => input.itemId === offer.secondItemId);
    if (first && second) {
      const pairDiscount = byId.get(offer.firstItemId).priceMinor
        + byId.get(offer.secondItemId).priceMinor - offer.bundlePriceMinor;
      if (pairDiscount > 0) {
        discount = Math.min(first.quantity, second.quantity) * pairDiscount;
      }
    }
  }

  return {
    lines,
    subtotalMinor: subtotal,
    discountMinor: discount,
    totalMinor: subtotal - discount,
  };
}

function seedDemoOrders() {
  const base = Date.now();
  const ago = (minutes) => new Date(base - minutes * 60_000).toISOString();
  demoOrders = [
    {
      id: 'd0000000-0000-4000-8000-000000009001',
      orderNumber: 'D-9001',
      customerName: 'Morgan',
      status: 'PAID',
      currency: 'USD',
      lines: [{ itemId: 'cappuccino', name: 'Cappuccino', unitPriceMinor: 450, quantity: 2, lineTotalMinor: 900 }],
      subtotalMinor: 900,
      discountMinor: 0,
      totalMinor: 900,
      createdAt: ago(75),
      paidAt: ago(70),
      version: 1,
      source: 'simulated',
    },
    {
      id: 'd0000000-0000-4000-8000-000000009002',
      orderNumber: 'D-9002',
      customerName: 'Alex',
      status: 'PAID',
      currency: 'USD',
      lines: [
        { itemId: 'cappuccino', name: 'Cappuccino', unitPriceMinor: 450, quantity: 1, lineTotalMinor: 450 },
        { itemId: 'croissant', name: 'Croissant', unitPriceMinor: 350, quantity: 1, lineTotalMinor: 350 },
      ],
      subtotalMinor: 800,
      discountMinor: 100,
      totalMinor: 700,
      createdAt: ago(48),
      paidAt: ago(45),
      version: 1,
      source: 'simulated',
    },
    {
      id: 'd0000000-0000-4000-8000-000000009003',
      orderNumber: 'D-9003',
      customerName: 'Sam',
      status: 'PENDING_PAYMENT',
      currency: 'USD',
      lines: [{ itemId: 'cookie', name: 'Cookie', unitPriceMinor: 250, quantity: 3, lineTotalMinor: 750 }],
      subtotalMinor: 750,
      discountMinor: 0,
      totalMinor: 750,
      createdAt: ago(9),
      paidAt: null,
      version: 0,
      source: 'simulated',
    },
  ];
}

// ---------- upstream proxies ----------

async function proxyUpstream(request, response, url, requestId) {
  const target = `${API_BASE}${url.pathname}${url.search}`;
  const headers = { ...request.headers };
  delete headers.host;
  delete headers.connection;
  delete headers['content-length'];
  delete headers['accept-encoding'];
  headers['x-request-id'] = requestId;

  const body = ['GET', 'HEAD'].includes(request.method) ? undefined : await readBody(request);
  const started = Date.now();

  try {
    const upstream = await fetch(target, {
      method: request.method,
      headers,
      body,
      redirect: 'manual',
    });
    const payload = await upstream.text();
    const skipped = new Set(['content-encoding', 'content-length', 'transfer-encoding', 'connection']);
    upstream.headers.forEach((value, key) => {
      if (!skipped.has(key.toLowerCase())) {
        response.setHeader(key, value);
      }
    });
    response.setHeader('x-request-id', requestId);
    response.statusCode = upstream.status;
    response.end(payload);

    const durationMs = Date.now() - started;
    const level = upstream.status >= 500 ? 'ERROR' : upstream.status >= 400 ? 'WARN' : 'INFO';
    recordActivity({ requestId, method: request.method, path: url.pathname, status: upstream.status, source: 'upstream', durationMs });
    log(level, 'api_proxy', {
      method: request.method,
      path: url.pathname,
      status: upstream.status,
      durationMs,
      requestId,
    });
  } catch (error) {
    sendError(response, 502, 'DEMO_UPSTREAM_ERROR', `Cannot reach the coffee-shop API at ${API_BASE}`, requestId, {
      error: sanitize(error?.message),
    });
    recordActivity({ requestId, method: request.method, path: url.pathname, status: 502, source: 'upstream', durationMs: Date.now() - started });
    log('ERROR', 'api_proxy_failed', { method: request.method, path: url.pathname, requestId, error: sanitize(error?.message) });
  }
}

async function fetchUpstreamPaidOrders(authorization, requestId) {
  try {
    const response = await fetch(`${API_BASE}/api/v1/owner/orders?status=PAID`, {
      headers: {
        authorization,
        'x-request-id': `${requestId}-paid`,
      },
    });
    if (!response.ok) {
      log('WARN', 'upstream_paid_queue_failed', { requestId, status: response.status });
      return [];
    }
    const body = await response.json();
    return (body.orders ?? []).map((order) => ({ ...order, source: 'upstream' }));
  } catch (error) {
    log('WARN', 'upstream_paid_queue_unavailable', { requestId, error: sanitize(error?.message) });
    return [];
  }
}

async function fetchUpstreamOrder(orderId, requestId) {
  const response = await fetch(`${API_BASE}/api/v1/orders/${encodeURIComponent(orderId)}`, {
    headers: { 'x-request-id': requestId },
  });
  const text = await response.text();
  return { status: response.status, body: parseJsonSafely(text) };
}

// ---------- owner demo API ----------

function markCatalogItem(itemId, patch, lastChange, requestId) {
  const item = findItem(itemId);
  const before = {
    priceMinor: item.priceMinor,
    availableStock: item.availableStock,
    available: item.available,
    version: item.version,
  };
  Object.assign(item, patch);
  item.version += 1;
  item.updatedAt = nowIso();
  item.lastChange = lastChange;
  item.modifiedLocally = true;
  log('INFO', lastChange, {
    requestId,
    itemId,
    before: `${before.priceMinor}/${before.availableStock}/${before.available}/v${before.version}`,
    after: `${item.priceMinor}/${item.availableStock}/${item.available}/v${item.version}`,
  });
  return item;
}

async function handleOwnerApi(request, response, url, requestId) {
  const started = Date.now();
  const { pathname } = url;
  const { method } = request;

  if (!requireOwner(request, response, requestId)) {
    recordActivity({ requestId, method, path: pathname, status: 401, source: 'local', outcome: 'unauthorized' });
    log('WARN', 'owner_auth_rejected', { requestId, path: pathname });
    return;
  }

  const finish = (status, source, outcome) => {
    const durationMs = Date.now() - started;
    recordActivity({ requestId, method, path: pathname, status, source, durationMs, outcome });
    const level = status >= 500 ? 'ERROR' : status >= 400 ? 'WARN' : 'INFO';
    log(level, 'owner_api', { requestId, method, path: pathname, status, durationMs, source, outcome });
  };

  try {
    if (method === 'GET' && pathname === '/api/owner/session') {
      sendJson(response, 200, {
        authenticated: true,
        username: OWNER_USER,
        backendUrl: API_BASE,
        catalogSource: catalogState.source,
        itemCount: catalogState.items.length,
        demoOrderCount: demoOrders.length,
        note: 'Catalog edits and order search are demo-only overlays; they are not persisted to coffee-shop.',
      }, requestId);
      finish(200, 'local', 'session');
      return;
    }

    if (method === 'GET' && pathname === '/api/owner/catalog') {
      sendJson(response, 200, {
        source: catalogState.source,
        currency: catalogState.currency,
        categories: catalogState.categories,
        items: catalogState.items,
        comboOffers: catalogState.comboOffers,
        generatedAt: nowIso(),
        note: 'Changes here are held in this demo process only.',
      }, requestId);
      finish(200, 'local', 'catalog_read');
      return;
    }

    if (method === 'POST' && /^\/api\/owner\/catalog\/[^/]+\/stock$/.test(pathname)) {
      const itemId = decodeURIComponent(pathname.split('/')[4]);
      const body = await readJson(request);
      if (!Number.isInteger(body.delta) || body.delta === 0) {
        throw httpError(400, 'VALIDATION_ERROR', 'delta must be a non-zero integer.');
      }
      const item = findItem(itemId);
      if (!item) {
        throw httpError(404, 'ITEM_NOT_FOUND', `Unknown item ${itemId}.`);
      }
      const nextStock = item.availableStock + body.delta;
      if (nextStock < 0) {
        throw httpError(409, 'INSUFFICIENT_STOCK', 'Stock cannot become negative.');
      }
      const updated = markCatalogItem(itemId, { availableStock: nextStock }, 'stock_adjusted', requestId);
      log('INFO', 'stock_adjustment_reason', { requestId, itemId, reason: sanitize(body.reason ?? 'not provided') });
      sendJson(response, 200, updated, requestId);
      finish(200, 'local', 'stock_adjusted');
      return;
    }

    if (method === 'PATCH' && pathname.startsWith('/api/owner/catalog/')) {
      const itemId = decodeURIComponent(pathname.slice('/api/owner/catalog/'.length));
      const body = await readJson(request);
      const allowed = new Set(['priceMinor', 'availableStock', 'available']);
      const unknown = Object.keys(body).filter((key) => !allowed.has(key));
      if (unknown.length) {
        throw httpError(400, 'VALIDATION_ERROR', `Unsupported field(s): ${unknown.join(', ')}.`);
      }
      if (!('priceMinor' in body) && !('availableStock' in body) && !('available' in body)) {
        throw httpError(400, 'VALIDATION_ERROR', 'At least one editable field is required.');
      }
      if ('priceMinor' in body && (!Number.isInteger(body.priceMinor) || body.priceMinor < 0)) {
        throw httpError(400, 'VALIDATION_ERROR', 'priceMinor must be a non-negative integer.');
      }
      if ('availableStock' in body && (!Number.isInteger(body.availableStock) || body.availableStock < 0)) {
        throw httpError(400, 'VALIDATION_ERROR', 'availableStock must be a non-negative integer.');
      }
      if ('available' in body && typeof body.available !== 'boolean') {
        throw httpError(400, 'VALIDATION_ERROR', 'available must be a boolean.');
      }
      if (!findItem(itemId)) {
        throw httpError(404, 'ITEM_NOT_FOUND', `Unknown item ${itemId}.`);
      }
      const patch = {};
      if ('priceMinor' in body) patch.priceMinor = body.priceMinor;
      if ('availableStock' in body) patch.availableStock = body.availableStock;
      if ('available' in body) patch.available = body.available;
      const updated = markCatalogItem(itemId, patch, 'catalog_patched', requestId);
      sendJson(response, 200, updated, requestId);
      finish(200, 'local', 'catalog_patched');
      return;
    }

    if (method === 'GET' && pathname === '/api/owner/orders') {
      const status = (url.searchParams.get('status') ?? 'ALL').toUpperCase();
      if (!['ALL', 'PAID', 'PENDING_PAYMENT'].includes(status)) {
        throw httpError(400, 'VALIDATION_ERROR', 'status must be ALL, PAID or PENDING_PAYMENT.');
      }
      const customer = (url.searchParams.get('customer') ?? '').trim().toLowerCase();
      const orderNumber = (url.searchParams.get('orderNumber') ?? '').trim().toLowerCase();
      const itemId = (url.searchParams.get('itemId') ?? '').trim().toLowerCase();

      const upstream = (status === 'ALL' || status === 'PAID')
        ? await fetchUpstreamPaidOrders(request.headers.authorization, requestId)
        : [];
      const byId = new Map();
      demoOrders.forEach((order) => byId.set(order.id, { ...order }));
      upstream.forEach((order) => byId.set(order.id, { ...order }));

      const orders = [...byId.values()].filter((order) => {
        if (status !== 'ALL' && order.status !== status) return false;
        if (customer && !String(order.customerName ?? '').toLowerCase().includes(customer)) return false;
        if (orderNumber && !String(order.orderNumber ?? '').toLowerCase().includes(orderNumber)) return false;
        if (itemId && !(order.lines ?? []).some((line) => line.itemId.toLowerCase().includes(itemId))) return false;
        return true;
      }).sort((a, b) => String(b.createdAt ?? '').localeCompare(String(a.createdAt ?? '')));

      const sourceSummary = {
        simulated: orders.filter((order) => order.source === 'simulated').length,
        upstream: orders.filter((order) => order.source === 'upstream').length,
      };
      sendJson(response, 200, {
        total: orders.length,
        filters: { status, customer, orderNumber, itemId },
        sourceSummary,
        orders,
      }, requestId);
      finish(200, 'local+upstream', 'orders_queried');
      return;
    }

    if (method === 'POST' && pathname === '/api/owner/demo/orders') {
      const body = await readJson(request);
      const customerName = typeof body.customerName === 'string' ? body.customerName.trim() : '';
      if (customerName.length < 1 || customerName.length > 80) {
        throw httpError(400, 'VALIDATION_ERROR', 'customerName must be 1-80 characters.');
      }
      if (!Array.isArray(body.items) || body.items.length < 1) {
        throw httpError(400, 'VALIDATION_ERROR', 'items must contain at least one line.');
      }
      const seen = new Set();
      const inputs = body.items.map((line) => {
        if (!line || typeof line.itemId !== 'string' || !Number.isInteger(line.quantity)) {
          throw httpError(400, 'VALIDATION_ERROR', 'Each line needs itemId and integer quantity.');
        }
        if (line.quantity < 1 || line.quantity > 20) {
          throw httpError(400, 'VALIDATION_ERROR', 'quantity must be between 1 and 20.');
        }
        if (seen.has(line.itemId)) {
          throw httpError(422, 'DUPLICATE_ORDER_LINE', `Duplicate item ${line.itemId}.`);
        }
        seen.add(line.itemId);
        const item = findItem(line.itemId);
        if (!item) {
          throw httpError(422, 'UNSUPPORTED_ITEM', `Unknown item ${line.itemId}.`);
        }
        if (!item.available) {
          throw httpError(422, 'ITEM_UNAVAILABLE', `${line.itemId} is not available.`);
        }
        return { itemId: line.itemId, quantity: line.quantity };
      });

      const priced = priceOrder(inputs);
      const order = {
        id: randomUUID(),
        orderNumber: `D-${demoOrderSeq++}`,
        customerName,
        status: 'PENDING_PAYMENT',
        currency: catalogState.currency,
        ...priced,
        createdAt: nowIso(),
        paidAt: null,
        version: 0,
        source: 'simulated',
      };
      demoOrders.unshift(order);
      log('INFO', 'demo_order_created', {
        requestId,
        orderId: order.id,
        orderNumber: order.orderNumber,
        totalMinor: order.totalMinor,
      });
      sendJson(response, 201, order, requestId);
      finish(201, 'local', 'demo_order_created');
      return;
    }

    if (method === 'POST' && /^\/api\/owner\/demo\/orders\/[^/]+\/pay$/.test(pathname)) {
      const orderId = decodeURIComponent(pathname.split('/')[5]);
      const body = await readJson(request);
      const outcome = String(body.outcome ?? '').toUpperCase();
      if (!['APPROVE', 'DECLINE'].includes(outcome)) {
        throw httpError(400, 'VALIDATION_ERROR', 'outcome must be APPROVE or DECLINE.');
      }
      const order = demoOrders.find((candidate) => candidate.id === orderId);
      if (!order) {
        throw httpError(404, 'ORDER_NOT_FOUND', `Unknown simulated order ${orderId}.`);
      }
      if (order.status === 'PAID' && outcome === 'APPROVE') {
        sendJson(response, 200, { outcome: 'APPROVED', order, replayed: true }, requestId);
        finish(200, 'local', 'demo_payment_replay');
        return;
      }
      if (outcome === 'DECLINE') {
        sendJson(response, 200, { outcome: 'DECLINED', order }, requestId);
        finish(200, 'local', 'demo_payment_declined');
        return;
      }

      for (const line of order.lines) {
        const item = findItem(line.itemId);
        if (!item || !item.available || item.availableStock < line.quantity) {
          throw httpError(409, 'INSUFFICIENT_STOCK', `Not enough stock for ${line.itemId}.`);
        }
      }
      for (const line of order.lines) {
        const item = findItem(line.itemId);
        item.availableStock -= line.quantity;
        item.version += 1;
        item.updatedAt = nowIso();
        item.lastChange = 'demo_payment';
        item.modifiedLocally = true;
      }
      order.status = 'PAID';
      order.paidAt = nowIso();
      order.version += 1;
      log('INFO', 'demo_payment_applied', { requestId, orderId: order.id, orderNumber: order.orderNumber });
      sendJson(response, 200, { outcome: 'APPROVED', order }, requestId);
      finish(200, 'local', 'demo_payment_approved');
      return;
    }

    if (method === 'GET' && pathname.startsWith('/api/owner/orders/')) {
      const orderId = decodeURIComponent(pathname.slice('/api/owner/orders/'.length));
      const localOrder = demoOrders.find((order) => order.id === orderId);
      if (localOrder) {
        sendJson(response, 200, localOrder, requestId);
        finish(200, 'local', 'order_lookup');
        return;
      }
      const upstream = await fetchUpstreamOrder(orderId, requestId);
      if (upstream.status === 200) {
        sendJson(response, 200, { ...upstream.body, source: 'upstream' }, requestId);
        finish(200, 'upstream', 'order_lookup');
        return;
      }
      sendJson(response, upstream.status, upstream.body, requestId);
      finish(upstream.status, 'upstream', 'order_lookup');
      return;
    }

    if (method === 'GET' && pathname === '/api/owner/activity') {
      sendJson(response, 200, { total: activity.length, events: activity }, requestId);
      finish(200, 'local', 'activity_read');
      return;
    }

    throw httpError(404, 'NOT_FOUND', 'Unknown owner demo endpoint.');
  } catch (error) {
    const status = error.status ?? 500;
    const code = error.code ?? 'DEMO_INTERNAL_ERROR';
    sendError(response, status, code, error.message, requestId, error.details ?? {});
    finish(status, 'local', 'error');
    log('ERROR', 'owner_api_error', { requestId, path: pathname, status, code, error: sanitize(error?.message) });
  }
}

// ---------- bootstrap ----------

const server = http.createServer(async (request, response) => {
  const url = new URL(request.url ?? '/', `http://${request.headers.host ?? 'localhost'}`);
  const requestId = requestIdFrom(request);

  if (url.pathname.startsWith('/api/owner/')) {
    await handleOwnerApi(request, response, url, requestId);
    return;
  }
  if (url.pathname.startsWith('/api/v1/')) {
    await proxyUpstream(request, response, url, requestId);
    return;
  }
  await serveStatic(response, url.pathname);
});

await loadCatalog();
seedDemoOrders();

server.listen(PORT, () => {
  log('INFO', 'owner_demo_ready', {
    port: PORT,
    apiBase: API_BASE,
    catalogSource: catalogState.source,
    url: `http://localhost:${PORT}`,
  });
});
