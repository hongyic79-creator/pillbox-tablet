import assert from 'node:assert/strict';
import http from 'node:http';
import { once } from 'node:events';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';
import { mkdtempSync, readdirSync, rmdirSync, unlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createApi } from './api.mjs';
import { hash, issueCredential, openStore } from './store.mjs';

test('device-scoped authentication and persistent synchronization', async () => {
  const directory = mkdtempSync(join(tmpdir(), 'pillbox-test-'));
  const file = join(directory, 'test.sqlite');
  let db = openStore(file);
  const create = db.prepare('INSERT INTO devices(id,timezone,auto_dispense,revision) VALUES(?,?,?,?)');
  create.run('box-1', 'Asia/Shanghai', 0, 'initial');
  create.run('other-box', 'Asia/Shanghai', 0, 'other');
  const tablet = issueCredential(db, 'box-1', 'tablet');
  const family = issueCredential(db, 'box-1', 'family');
  const firmware = issueCredential(db, 'box-1', 'firmware');
  const other = issueCredential(db, 'other-box', 'family');
  let server, origin;
  async function start() {
    server = http.createServer(createApi(db));
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    origin = 'http://127.0.0.1:' + server.address().port;
  }
  async function close() {
    await new Promise(resolve => server.close(resolve));
    db.close();
  }
  async function send(path, actor, payload, status = 200) {
    const headers = actor ? { Authorization: 'Bearer ' + actor.token } : {};
    if (payload !== undefined) headers['Content-Type'] = 'application/json';
    const res = await fetch(origin + path, { headers, method: payload === undefined ? 'GET' : 'POST',
      body: payload === undefined ? undefined : JSON.stringify(payload) });
    const data = await res.json();
    assert.equal(res.status, status, JSON.stringify(data));
    return data;
  }
  const base = '/v1/devices/box-1';
  const bind = '/v1/devices/bind';
  await start();
  try {
    await send('/healthz');
    await send(base + '/plans', null, undefined, 401);
    await send(base + '/plans', family, undefined, 403);
    await send(bind, family, {}, 403);
    await send(bind, family, { pairingCode: tablet.pairingCode }, 403);
    for (const actor of [tablet, family, other]) {
      assert.equal((await send(bind, actor, { pairingCode: actor.pairingCode })).deviceId, actor.deviceId);
    }
    assert.equal((await send(bind, family, {})).deviceId, family.deviceId);
    const code = randomBytes(16).toString('base64url');
    const installation = randomBytes(32).toString('base64url');
    db.prepare('INSERT INTO invites(code_hash,device_id,role,expires_at) VALUES(?,?,?,?)')
      .run(hash(code), 'box-1', 'family', Date.now() + 60_000);
    await send('/v1/activate', null, { code, installation, role: 'tablet' }, 403);
    const activation = await send('/v1/activate', null, { code, installation, role: 'family' });
    assert.equal(activation.deviceId, 'box-1');
    assert.deepEqual(await send('/v1/activate', null, { code, installation, role: 'family' }), activation);
    await send('/v1/activate', null, { code, installation: randomBytes(32).toString('base64url'), role: 'family' }, 409);
    await send(base + '/plans', activation);
    db.prepare('UPDATE invites SET expires_at=? WHERE code_hash=?').run(Date.now() - 1, hash(code));
    await send('/v1/activate', null, { code, installation, role: 'family' }, 403);
    await send(base + '/plans', other, undefined, 403);
    assert.equal((await send(base + '/status', family)).online, false);
    const time = '07:00';
    const plan = { id: 'plan-1', time, name: 'Test plan', dose: 'Test only', bay: 1, enabled: true, autoDispense: false };
    const loaded = await send(base + '/plans', family);
    assert.equal(loaded.autoDispenseAllowed, false);
    assert.deepEqual(loaded.plans, []);
    const update = { baseRevision: loaded.revision, timezone: 'Asia/Shanghai', plans: [plan] };
    await send(base + '/plans', family, { ...update, plans: [{ ...plan, autoDispense: true }] }, 422);
    const submitted = await send(base + '/plans', family, update);
    await send(base + '/plans', family, update, 409);
    const received = await send(base + '/plans', tablet);
    assert.equal(received.plans[0].time, time);
    assert.equal(received.revision, submitted.revision);
    const receipt = { revision: received.revision };
    await send(base + '/plans/tablet-receipt', family, receipt, 403);
    await send(base + '/plans/tablet-receipt', tablet, receipt);
    const tabletOnly = await send(base + '/plans', family);
    assert.equal(tabletOnly.tabletRevision, receipt.revision);
    assert.equal(tabletOnly.appliedRevision, '');
    await send(base + '/plans/firmware-receipt', tablet, receipt, 403);
    assert.equal((await send(base + '/heartbeat', firmware, {})).revision, receipt.revision);
    assert.equal((await send(base + '/status', family)).online, true);
    await send(base + '/plans/firmware-receipt', firmware, receipt);

    const at = new Date().toISOString();
    const manual = { id: 'event-1', at, name: plan.name, planId: plan.id, type: 'taken', source: 'manual' };
    await send(base + '/events/manual', family, { items: [manual] }, 403);
    for (let i = 0; i < 2; i++) assert.equal((await send(base + '/events/manual', tablet, { items: [manual] })).accepted, 1);
    await send(base + '/events/manual', tablet, { items: [{ ...manual, name: 'changed' }] }, 409);
    assert.deepEqual((await send(base + '/events?days=30', family)).items, [manual]);
    await send(base + '/samples', firmware, { items: [
      { id: 'sample-1', at, metric: 'spo2', value: 97, unit: '%', source: 'oximeter' },
      { id: 'sample-2', at: new Date(Date.now() - 9 * 86_400_000).toISOString(), metric: 'spo2', value: 93, unit: '%', source: 'oximeter' },
    ] });
    const trend = await send(base + '/trends?metric=spo2&days=7&baselineDays=28', family);
    assert.equal(trend.currentMean, 97);
    assert.equal(trend.baselineMean, 93);
    db.prepare('INSERT INTO alerts(device_id,id,at,body) VALUES(?,?,?,?)').run('box-1','alert-1', Date.now(),
      JSON.stringify({ id: 'alert-1', level: 'attention', message: 'Test alert' }));
    assert.equal((await send(base + '/alerts', family)).items[0].level, 'attention');
    const summary = await send('/v1/mood/weekly', tablet, { deviceId: 'box-1', timezone: 'Asia/Shanghai', days: 7,
      entries: [{ date: at.slice(0, 10), score: 4, source: 'self' }] });
    assert.equal(summary.source, 'statistics');
    await send('/v1/chat', tablet, { deviceId: 'box-1', text: 'probe' }, 503);
    await close();
    db = openStore(file);
    await start();
    assert.equal((await send(base + '/plans', family)).appliedRevision, receipt.revision);
    assert.deepEqual((await send(base + '/events', family)).items, [manual]);
    db.prepare('UPDATE credentials SET revoked=1 WHERE id=?').run(family.id);
    await send(base + '/plans', family, undefined, 401);
  } finally {
    await close();
    for (const entry of readdirSync(directory)) unlinkSync(join(directory, entry));
    rmdirSync(directory);
  }
});
