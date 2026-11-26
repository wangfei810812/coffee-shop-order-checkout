import http from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { randomUUID } from 'node:crypto';

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC_ROOT = path.join(ROOT, 'public');

const PORT = Number(process.env.DEMO_PORT ?? 3000);
const API_BASE = (process.env.COFFEE_API_BASE ?? 'http://localhost:8080').replace(/\/+$/, '');

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
};

function log(level, message, fields = {}) {
  const suffix = Object.entries(fields)
    .filter(([, value]) => value !== undefined && value !== null && value !== '')
    .map(([key, value]) => `${key}=${value}`)
    .join(' ');
  console.log(`${new Date().toISOString()} ${level} [demo] ${message}${suffix ? ` ${suffix}` : ''}`);
}

async function readBody(request) {
  const chunks = [];
  for await (const chunk of request) {
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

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

async function proxyApi(request, response, url) {
  const target = `${API_BASE}${url.pathname}${url.search}`;
  const requestId = request.headers['x-request-id'] ?? `web-${randomUUID()}`;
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

    const skip = new Set(['content-encoding', 'content-length', 'transfer-encoding', 'connection']);
    upstream.headers.forEach((value, key) => {
      if (!skip.has(key.toLowerCase())) {
        response.setHeader(key, value);
      }
    });
    response.setHeader('x-request-id', requestId);
    response.statusCode = upstream.status;
    response.end(payload);

    const level = upstream.status >= 500 ? 'ERROR' : upstream.status >= 400 ? 'WARN' : 'INFO';
    log(level, 'api_proxy', {
      method: request.method,
      path: url.pathname,
      status: upstream.status,
      durationMs: Date.now() - started,
      requestId,
    });
  } catch (error) {
    response.statusCode = 502;
    response.setHeader('content-type', 'application/json; charset=utf-8');
    response.setHeader('x-request-id', requestId);
    response.end(JSON.stringify({
      code: 'DEMO_UPSTREAM_ERROR',
      message: `Cannot reach the coffee-shop API at ${API_BASE}`,
      details: { error: error?.message ?? String(error) },
    }));
    log('ERROR', 'api_proxy_failed', {
      method: request.method,
      path: url.pathname,
      requestId,
      error: error?.message,
    });
  }
}

const server = http.createServer(async (request, response) => {
  const url = new URL(request.url ?? '/', `http://${request.headers.host ?? 'localhost'}`);
  if (url.pathname.startsWith('/api/')) {
    await proxyApi(request, response, url);
  } else {
    await serveStatic(response, url.pathname);
  }
});

server.listen(PORT, () => {
  log('INFO', 'demo_server_ready', {
    port: PORT,
    apiBase: API_BASE,
    url: `http://localhost:${PORT}`,
  });
});
