import http from 'node:http';
import { randomUUID } from 'node:crypto';

const port = Number(process.env.PILLBOX_DEMO_PORT ?? 8787);
const deviceId = 'demo-box';
const tabletToken = 'demo-tablet-token';
const familyToken = 'demo-family-token';
const planState = {
  revision: randomUUID(), tabletRevision: '', appliedRevision: '',
  timezone: 'Asia/Shanghai', tabletSync: true, plans: [],
};
const events = new Map();

class RequestError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}
function requireValue(condition, message, status = 400) {
  if (!condition) throw new RequestError(status, message);
}
function respond(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(body));
}
async function readJson(request) {
  const chunks = [];
  let length = 0;
  for await (const chunk of request) {
    length += chunk.length;
    if (length > 256 * 1024) throw new RequestError(413, 'Request too large');
    chunks.push(chunk);
  }
  try {
    const body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    requireValue(body && typeof body === 'object' && !Array.isArray(body), 'Expected object');
    return body;
  } catch { throw new RequestError(400, 'Invalid JSON object'); }
}
function validatePlans(plans, timezone) {
  requireValue(typeof timezone === 'string', 'Invalid timezone');
  try { new Intl.DateTimeFormat('en', { timeZone: timezone }); }
  catch { throw new RequestError(400, 'Invalid timezone'); }
  requireValue(Array.isArray(plans) && plans.length <= 100, 'Invalid plan array');
  const ids = new Set();
  const slots = new Set();
  for (const plan of plans) {
    requireValue(plan && typeof plan.id === 'string' && plan.id.length <= 128 && plan.id.length &&
      typeof plan.name === 'string' && plan.name.trim() && plan.name.length <= 200 &&
      typeof plan.dose === 'string' && plan.dose.trim() && plan.dose.length <= 200 &&
      typeof plan.time === 'string' && /^(?:[01][0-9]|2[0-3]):[0-5][0-9]$/.test(plan.time) &&
      Number.isInteger(plan.bay) && plan.bay >= 1 && plan.bay <= 7 &&
      typeof plan.enabled === 'boolean' && typeof plan.autoDispense === 'boolean', 'Invalid plan');
    const slot = plan.time + '/' + plan.bay;
    requireValue(!ids.has(plan.id) && !slots.has(slot), 'Duplicate plan or slot');
    ids.add(plan.id);
    slots.add(slot);
  }
}
const server = http.createServer(async (request, response) => {
  try {
    const method = request.method;
    const url = new URL(request.url, 'http://127.0.0.1');
    const { pathname } = url;
    const authorization = request.headers.authorization;
    const tablet = authorization === 'Bearer ' + tabletToken;
    requireValue(tablet || authorization === 'Bearer ' + familyToken, 'Invalid demo token', 401);

    if (method === 'POST' && pathname === '/v1/devices/bind') {
      const body = await readJson(request);
      requireValue(body.pairingCode === (tablet ? 'TBL-DEMO' : 'FAM-DEMO'), 'Invalid pairing code', 403);
      return respond(response, 200, { deviceId });
    }
    const prefix = '/v1/devices/' + deviceId + '/';
    requireValue(pathname.startsWith(prefix), 'Unknown device or route', 404);
    const route = pathname.slice(prefix.length);
    if (method === 'GET' && route === 'status') {
      return respond(response, 200, { online: false, provisioningState: 'demo_no_firmware' });
    }
    if (method === 'GET' && route === 'plans') return respond(response, 200, planState);
    if (method === 'POST' && route === 'plans') {
      const body = await readJson(request);
      requireValue(body.baseRevision === planState.revision, 'Stale revision', 409);
      validatePlans(body.plans, body.timezone);
      Object.assign(planState, { revision: randomUUID(), plans: body.plans, timezone: body.timezone });
      return respond(response, 200, planState);
    }
    if (method === 'POST' && route === 'plans/tablet-receipt') {
      requireValue(tablet, 'Tablet credential required', 403);
      const { revision } = await readJson(request);
      requireValue(revision === planState.revision, 'Stale revision', 409);
      planState.tabletRevision = revision;
      return respond(response, 200, { tabletRevision: revision });
    }
    if (method === 'POST' && route === 'events/manual') {
      requireValue(tablet, 'Tablet credential required', 403);
      const { items } = await readJson(request);
      requireValue(Array.isArray(items) && items.length > 0 && items.length <= 100, 'Invalid event batch');
      for (const item of items) {
        requireValue(item && typeof item.id === 'string' && item.id.length && item.id.length <= 128 &&
          typeof item.at === 'string' && Number.isFinite(Date.parse(item.at)) &&
          typeof item.name === 'string' && item.name.length <= 200 &&
          typeof item.planId === 'string' && item.planId.length <= 128 &&
          item.source === 'manual' && item.type === 'taken', 'Invalid manual event');
      }
      for (const { id, at, name, planId } of items) {
        if (!events.has(id)) events.set(id, { id, at, name, planId, source: 'manual', type: 'taken' });
      }
      return respond(response, 200, { accepted: items.length });
    }
    if (method === 'GET' && route === 'events') {
      const days = Number(url.searchParams.get('days') ?? 30);
      requireValue(Number.isInteger(days) && days >= 1 && days <= 30, 'Invalid days');
      const since = Date.now() - days * 86_400_000;
      return respond(response, 200, { items: [...events.values()].filter(item => Date.parse(item.at) >= since) });
    }
    if (method === 'GET' && route === 'alerts') return respond(response, 200, { items: [] });
    respond(response, 404, { message: 'Endpoint is outside this local demo' });
  } catch (error) {
    respond(response, error.status ?? 500, { message: error.status ? error.message : 'Local service error' });
  }
});
server.listen(port, '127.0.0.1', () => console.log('Pillbox local demo listening on http://127.0.0.1:' + server.address().port));
