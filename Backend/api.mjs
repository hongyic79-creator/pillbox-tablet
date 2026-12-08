import { createHmac, randomUUID } from 'node:crypto';
import { hash, transaction } from './store.mjs';
import { OcrError } from './ocr.mjs';

const DAY = 86_400_000;
const roles = ['tablet', 'family'];
const planSlot = /^(?:[01][0-9]|2[0-3]):[0-5][0-9]$/;
const utcTime = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/;
const identifier = /^[A-Za-z0-9_-]{1,128}$/;

class Problem extends Error {
  constructor(status, message) { super(message); this.status = status; }
}
function requireValue(value, message, status = 400) {
  if (!value) throw new Problem(status, message);
}
function record(value) { return value !== null && typeof value === 'object' && !Array.isArray(value); }
function string(value, max) { return typeof value === 'string' && value.trim().length > 0 && value.length <= max; }
function id(value) { return typeof value === 'string' && identifier.test(value); }
function time(value) {
  requireValue(typeof value === 'string' && utcTime.test(value), 'Expected UTC timestamp');
  const result = Date.parse(value);
  requireValue(Number.isFinite(result) && new Date(result).toISOString().slice(0, 19) === value.slice(0, 19)
    && result <= Date.now() + 5 * 60_000, 'Invalid timestamp');
  return result;
}
function zone(value) {
  requireValue(string(value, 80), 'Invalid timezone');
  try { new Intl.DateTimeFormat('en', { timeZone: value }); }
  catch { throw new Problem(400, 'Invalid timezone'); }
  return value;
}
function days(url, key, fallback, max) {
  const value = Number(url.searchParams.get(key) ?? fallback);
  requireValue(Number.isInteger(value) && value >= 1 && value <= max, 'Invalid time window');
  return value;
}
function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify(body));
}
async function body(request, limit = 256 * 1024) {
  requireValue(/^application\/json(?:;|$)/i.test(request.headers['content-type'] ?? ''), 'Expected application/json', 415);
  requireValue(Number(request.headers['content-length'] ?? 0) <= limit, 'Request too large', 413);
  const chunks = [];
  let length = 0;
  for await (const chunk of request) {
    length += chunk.length;
    requireValue(length <= limit, 'Request too large', 413);
    chunks.push(chunk);
  }
  let decoded;
  try { decoded = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
  catch { throw new Problem(400, 'Invalid JSON'); }
  requireValue(record(decoded), 'Expected JSON object');
  return decoded;
}

export function createApi(db, { provider, recognizeOcr } = {}) {
  const credential = db.prepare('SELECT * FROM credentials WHERE token_hash=? AND revoked=0');
  const readDevice = db.prepare('SELECT * FROM devices WHERE id=?');
  const authorize = (request) => {
    const match = /^Bearer ([A-Za-z0-9_-]{43})$/i.exec(request.headers.authorization ?? '');
    const user = match && credential.get(hash(match[1]));
    requireValue(user, 'Missing or invalid access token', 401);
    return user;
  };
  const access = (user, deviceId, allowed) => {
    requireValue(user.bound && user.device_id === deviceId && allowed.includes(user.role), 'This token cannot access the device or action', 403);
    return readDevice.get(deviceId);
  };
  const reportPlans = (device) => ({
    revision: device.revision, tabletRevision: device.tablet_revision, appliedRevision: device.applied_revision,
    timezone: device.timezone, tabletSync: true, autoDispenseAllowed: Boolean(device.auto_dispense),
    plans: JSON.parse(device.plans),
  });
  async function activate(request) {
    const { code, installation, role } = await body(request, 4096);
    requireValue(typeof code === 'string' && /^[A-Za-z0-9_-]{22}$/.test(code)
      && typeof installation === 'string' && /^[A-Za-z0-9_-]{43}$/.test(installation)
      && roles.includes(role), 'Invalid activation request');
    return transaction(db, () => {
      const codeHash = hash(code), requestHash = hash(installation);
      const invite = db.prepare('SELECT * FROM invites WHERE code_hash=?').get(codeHash);
      requireValue(invite && invite.role === role && invite.expires_at >= Date.now(),
        'Activation code is invalid or expired', 403);
      const token = createHmac('sha256', installation).update('pillbox-activation-v1:' + code).digest('base64url');
      if (invite.credential_id) {
        const previous = db.prepare('SELECT revoked FROM credentials WHERE id=?').get(invite.credential_id);
        requireValue(invite.request_hash === requestHash && previous && !previous.revoked,
          'Activation code has already been used', 409);
      } else {
        const credentialId = randomUUID();
        db.prepare('INSERT INTO credentials(id,token_hash,device_id,role,bound) VALUES(?,?,?,?,1)')
          .run(credentialId, hash(token), invite.device_id, role);
        db.prepare('UPDATE invites SET request_hash=?,credential_id=? WHERE code_hash=?')
          .run(requestHash, credentialId, codeHash);
      }
      return { deviceId: invite.device_id, token };
    });
  }
  async function bind(request, user) {
    requireValue(roles.includes(user.role), 'Only apps bind with a pairing code', 403);
    const { pairingCode } = await body(request);
    return transaction(db, () => {
      const current = db.prepare('SELECT * FROM credentials WHERE id=? AND revoked=0').get(user.id);
      requireValue(current, 'Missing or invalid access token', 401);
      if (current.bound && pairingCode === undefined) return { deviceId: current.device_id };
      requireValue(typeof pairingCode === 'string' && /^[A-Za-z0-9_-]{22}$/.test(pairingCode)
        && current.pairing_hash === hash(pairingCode) && (current.bound || current.pairing_until >= Date.now()),
        'Invalid or expired pairing code', 403);
      db.prepare('UPDATE credentials SET bound=1 WHERE id=?').run(current.id);
      return { deviceId: current.device_id };
    });
  }
  function plansFrom(value, device) {
    requireValue(Array.isArray(value) && value.length <= 100, 'Expected up to 100 plans');
    const ids = new Set(), slots = new Set();
    return value.map((p) => {
      requireValue(record(p) && id(p.id) && typeof p.time === 'string' && planSlot.test(p.time) && string(p.name, 200) && string(p.dose, 200)
        && Number.isInteger(p.bay) && p.bay >= 1 && p.bay <= 7
        && typeof p.enabled === 'boolean' && typeof p.autoDispense === 'boolean', 'Invalid plan');
      requireValue(!p.enabled || !p.autoDispense || device.auto_dispense, 'Automatic dispensing is disabled for this device', 422);
      const slot = p.time + '/' + p.bay;
      requireValue(!ids.has(p.id) && (!p.enabled || !slots.has(slot)), 'Duplicate plan or active slot');
      ids.add(p.id);
      if (p.enabled) slots.add(slot);
      return { id: p.id, time: p.time, name: p.name.trim(), dose: p.dose.trim(), bay: p.bay, enabled: p.enabled, autoDispense: p.autoDispense };
    });
  }
  async function writePlans(request, device) {
    const data = await body(request);
    requireValue(id(data.baseRevision), 'Missing plan revision');
    const timezone = zone(data.timezone);
    const plans = JSON.stringify(plansFrom(data.plans, device));
    const updated = db.prepare('UPDATE devices SET revision=?, timezone=?, plans=? WHERE id=? AND revision=? RETURNING *')
      .get(randomUUID(), timezone, plans, device.id, data.baseRevision);
    requireValue(updated, 'Plan revision has changed. Read the current plan and retry.', 409);
    return reportPlans(updated);
  }
  async function receipt(request, device, isTablet) {
    const { revision } = await body(request);
    requireValue(typeof revision === 'string', 'Missing revision');
    const update = isTablet
      ? db.prepare('UPDATE devices SET tablet_revision=? WHERE id=? AND revision=?')
      : db.prepare('UPDATE devices SET applied_revision=? WHERE id=? AND revision=?');
    requireValue(update.run(revision, device.id, revision).changes === 1, 'Plan revision has changed', 409);
    return isTablet ? { tabletRevision: revision } : { appliedRevision: revision };
  }
  function eventOf(item, manual) {
    requireValue(record(item) && id(item.id) && id(item.planId) && string(item.name, 200), 'Invalid event');
    const at = time(item.at);
    const entry = { id: item.id, at: item.at, name: item.name.trim(), planId: item.planId };
    if (manual) {
      requireValue(item.type === 'taken' && item.source === 'manual', 'Expected manual taken record');
      return { at, entry: { ...entry, type: 'taken', source: 'manual' } };
    }
    requireValue(['dispensed', 'taken', 'missed', 'fault'].includes(item.type) && id(item.executionId)
      && Number.isInteger(item.bay) && item.bay >= 1 && item.bay <= 7 && string(item.result, 100), 'Invalid firmware event');
    const firmware = { ...entry, type: item.type, source: 'device', executionId: item.executionId, bay: item.bay, result: item.result };
    if (string(item.faultCode, 80)) firmware.faultCode = item.faultCode;
    return { at, entry: firmware };
  }
  function sampleOf(item) {
    requireValue(record(item) && id(item.id) && typeof item.value === 'number' && Number.isFinite(item.value)
      && string(item.source, 80), 'Invalid sample');
    const definition = { spo2: ['%', 1, 100], heartRate: ['bpm', 1, 400], weight: ['g', 0, 100000] };
    const range = Object.hasOwn(definition, item.metric) && definition[item.metric];
    requireValue(range && item.unit === range[0] && item.value >= range[1] && item.value <= range[2], 'Invalid metric, unit or value');
    const at = time(item.at);
    const entry = { id: item.id, at: item.at, metric: item.metric, unit: item.unit, value: item.value, source: item.source };
    if (item.quality !== undefined) {
      requireValue(item.quality === 'valid', 'Only validated sensor samples are accepted');
      entry.quality = item.quality;
    }
    return { at, entry };
  }
  async function append(request, device, type) {
    const { items } = await body(request);
    requireValue(Array.isArray(items) && items.length > 0 && items.length <= 100, 'Expected 1–100 items');
    const parsed = items.map(item => type === 'samples' ? sampleOf(item) : eventOf(item, type === 'manual'));
    const samples = type === 'samples';
    const get = db.prepare(samples ? 'SELECT body FROM samples WHERE device_id=? AND id=?' : 'SELECT body FROM events WHERE device_id=? AND id=?');
    const insert = db.prepare(samples
      ? 'INSERT INTO samples(device_id,id,at,metric,value,body) VALUES(?,?,?,?,?,?)'
      : 'INSERT INTO events(device_id,id,at,body) VALUES(?,?,?,?)');
    return transaction(db, () => {
      for (const { at, entry } of parsed) {
        const serialized = JSON.stringify(entry);
        const previous = get.get(device.id, entry.id);
        if (previous) {
          requireValue(previous.body === serialized, 'The same item ID already has different data', 409);
        } else if (samples) {
          insert.run(device.id, entry.id, at, entry.metric, entry.value, serialized);
        } else {
          insert.run(device.id, entry.id, at, serialized);
        }
      }
      return { accepted: parsed.length };
    });
  }
  function history(device, query, url) {
    const since = Date.now() - days(url, 'days', 30, 90) * DAY;
    const rows = db.prepare(query).all(device.id, since);
    return { items: rows.map(row => JSON.parse(row.body)), truncated: rows.length === 1000 };
  }
  function trends(device, url) {
    const metric = url.searchParams.get('metric') ?? 'spo2';
    requireValue(['spo2', 'heartRate', 'weight'].includes(metric), 'Unknown metric');
    const now = Date.now(), boundary = now - days(url, 'days', 7, 90) * DAY;
    const baseline = boundary - days(url, 'baselineDays', 28, 90) * DAY;
    const average = db.prepare('SELECT AVG(value) AS mean FROM samples WHERE device_id=? AND metric=? AND at>=? AND at<?');
    const mean = (start, end) => {
      const { mean } = average.get(device.id, metric, start, end);
      return mean === null ? null : Math.round(mean * 100) / 100;
    };
    const points = db.prepare('SELECT at, value FROM samples WHERE device_id=? AND metric=? AND at>=? AND at<? ORDER BY at DESC LIMIT 500')
      .all(device.id, metric, boundary, now + 1).reverse().map(p => ({ at: new Date(p.at).toISOString(), value: p.value }));
    return { currentMean: mean(boundary, now + 1), baselineMean: mean(baseline, boundary), points };
  }
  async function assist(request, user, route) {
    requireValue(user.bound && user.role === 'tablet', 'Tablet authorization required', 403);
    const data = await body(request, route === 'ocr' ? 6 * 1024 * 1024 : 32 * 1024);
    if (route === 'ocr') {
      requireValue(data.contentType === 'image/jpeg' && typeof data.imageBase64 === 'string' && data.imageBase64.startsWith('/9j/')
        && data.imageBase64.length <= 5_600_000 && data.imageBase64.length % 4 === 0
        && /^[A-Za-z0-9+/]+={0,2}$/.test(data.imageBase64), 'Expected a base64 JPEG of at most 4 MiB');
      if (recognizeOcr) return { text: await recognizeOcr(data.imageBase64) };
      requireValue(provider, 'OCR is not configured', 503);
      return { text: await provider('ocr', { contentType: 'image/jpeg', imageBase64: data.imageBase64 }, 'text') };
    }
    access(user, data.deviceId, ['tablet']);
    if (route === 'chat') {
      requireValue(string(data.text, 4000), 'Provide message text up to 4000 characters');
      requireValue(provider, 'Chat upstream is not configured', 503);
      return { reply: await provider('chat', { text: data.text }, 'reply') };
    }
    zone(data.timezone);
    requireValue(data.days === 7 && Array.isArray(data.entries) && data.entries.length >= 1 && data.entries.length <= 7, 'Expected 1–7 daily scores');
    const dates = new Set();
    const entries = data.entries.map((item) => {
      requireValue(record(item) && typeof item.date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(item.date)
        && Number.isFinite(Date.parse(item.date)) && new Date(item.date).toISOString().slice(0, 10) === item.date
        && !dates.has(item.date) && item.source === 'self' && Number.isInteger(item.score) && item.score >= 1 && item.score <= 5, 'Invalid daily score');
      dates.add(item.date);
      return { date: item.date, score: item.score };
    });
    const scores = entries.map(item => item.score).sort((a, b) => a - b);
    const middle = Math.floor(scores.length / 2);
    const median = scores.length % 2 ? scores[middle] : (scores[middle - 1] + scores[middle]) / 2;
    const baseline = data.trend?.baselineMedian;
    const baselineDays = data.trend?.baselineDays;
    const reference = Number.isFinite(baseline) && baseline >= 1 && baseline <= 5 &&
      Number.isInteger(baselineDays) && baselineDays >= 7 && baselineDays <= 28 ? baseline : null;
    if (provider) {
      return { summary: await provider('mood/weekly', { entries, recentMedian: median, baselineMedian: reference,
        guidance: 'Summarize self-reports in Chinese. Do not diagnose, alter alert levels or recommend medication.' }, 'summary'), source: 'provider' };
    }
    return { summary: '已记录 ' + scores.length + '/7 天，本周自评中位数 ' + median + ' 分。' +
      (reference === null ? '当前没有足够的个人基线。' : '平板提供的个人基线中位数为 ' + reference + ' 分。'), source: 'statistics' };
  }

  return async (request, response) => {
    try {
      const method = request.method;
      const url = new URL(request.url, 'http://localhost');
      const path = url.pathname;
      if (method === 'GET' && path === '/healthz') return json(response, 200, { status: 'ok' });
      if (method === 'POST' && path === '/v1/activate') return json(response, 200, await activate(request));
      const user = authorize(request);
      if (method === 'POST' && path === '/v1/devices/bind') return json(response, 200, await bind(request, user));
      if (method === 'POST' && ['/v1/chat', '/v1/ocr', '/v1/mood/weekly'].includes(path)) {
        return json(response, 200, await assist(request, user, path.slice(4)));
      }
      const match = /^\/v1\/devices\/([A-Za-z0-9_-]{1,64})\/(.+)$/.exec(path);
      requireValue(match, 'Unknown endpoint', 404);
      const [, deviceId, route] = match;
      let result;
      switch (method + ' ' + route) {
        case 'GET status': {
          const d = access(user, deviceId, roles);
          const online = d.last_seen !== null && Date.now() - d.last_seen <= 120_000;
          result = { online, lastSeen: d.last_seen === null ? null : new Date(d.last_seen).toISOString(),
            provisioningState: !online && d.provisioning_state === 'online' ? 'offline' : d.provisioning_state };
          break;
        }
        case 'GET plans': result = reportPlans(access(user, deviceId, [...roles, 'firmware'])); break;
        case 'POST plans': result = await writePlans(request, access(user, deviceId, roles)); break;
        case 'POST plans/tablet-receipt': result = await receipt(request, access(user, deviceId, ['tablet']), true); break;
        case 'POST plans/firmware-receipt': result = await receipt(request, access(user, deviceId, ['firmware']), false); break;
        case 'POST heartbeat': {
          const d = access(user, deviceId, ['firmware']);
          const { provisioningState = 'online' } = await body(request);
          requireValue(['unprovisioned', 'connecting', 'online', 'failed'].includes(provisioningState), 'Unknown provisioning state');
          db.prepare('UPDATE devices SET last_seen=?, provisioning_state=? WHERE id=?').run(Date.now(), provisioningState, d.id);
          result = { revision: readDevice.get(d.id).revision };
          break;
        }
        case 'POST events/manual': result = await append(request, access(user, deviceId, ['tablet']), 'manual'); break;
        case 'POST events': result = await append(request, access(user, deviceId, ['firmware']), 'events'); break;
        case 'POST samples': result = await append(request, access(user, deviceId, ['firmware']), 'samples'); break;
        case 'GET events': result = history(access(user, deviceId, roles), 'SELECT body FROM events WHERE device_id=? AND at>=? ORDER BY at DESC LIMIT 1000', url); break;
        case 'GET samples': result = history(access(user, deviceId, roles), 'SELECT body FROM samples WHERE device_id=? AND at>=? ORDER BY at DESC LIMIT 1000', url); break;
        case 'GET alerts': result = history(access(user, deviceId, roles), 'SELECT body FROM alerts WHERE device_id=? AND at>=? ORDER BY at DESC LIMIT 1000', url); break;
        case 'GET trends': result = trends(access(user, deviceId, roles), url); break;
        default: throw new Problem(404, 'Unknown endpoint');
      }
      json(response, 200, result);
    } catch (error) {
      if (response.destroyed) return;
      if ((error instanceof Problem || error instanceof OcrError)) json(response, error.status, { message: error.message });
      else {
        console.error('Backend request failed:', error.code ?? error.name);
        json(response, 500, { message: 'Internal server error' });
      }
    }
  };
}

export function configureProvider(endpoint, token) {
  if (!endpoint) return undefined;
  const base = new URL(endpoint);
  requireValue(base.protocol === 'https:' && !base.username && !base.password && !base.search && !base.hash && token,
    'Provider requires a trusted HTTPS URL and its own token');
  return async (route, input, field) => {
    try {
      const response = await fetch(base.href.replace(/\/+$/, '') + '/' + route, {
        method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
        body: JSON.stringify(input), redirect: 'error', signal: AbortSignal.timeout(12_000),
      });
      requireValue(response.ok, 'Upstream returned an error', 502);
      let length = 0;
      const chunks = [];
      for await (const chunk of response.body) {
        length += chunk.length;
        requireValue(length <= 64 * 1024, 'Upstream response is too large', 502);
        chunks.push(chunk);
      }
      const value = JSON.parse(Buffer.concat(chunks).toString('utf8'))[field];
      requireValue(typeof value === 'string' && value.length <= 20_000, 'Invalid upstream result', 502);
      return value;
    } catch (error) {
      if (error instanceof Problem) throw error;
      throw new Problem(502, 'Upstream could not complete the request');
    }
  };
}
