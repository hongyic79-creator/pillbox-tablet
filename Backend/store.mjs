import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { mkdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';

export function openStore(path = process.env.PILLBOX_DB ?? fileURLToPath(new URL('./data/pillbox.sqlite', import.meta.url))) {
  if (path !== ':memory:') mkdirSync(dirname(resolve(path)), { recursive: true, mode: 0o700 });
  const db = new DatabaseSync(path);
  db.exec(`
    PRAGMA foreign_keys = ON;
    PRAGMA busy_timeout = 5000;
    PRAGMA journal_mode = WAL;
    CREATE TABLE IF NOT EXISTS devices (
      id TEXT PRIMARY KEY, timezone TEXT NOT NULL, auto_dispense INTEGER NOT NULL,
      revision TEXT NOT NULL, tablet_revision TEXT NOT NULL DEFAULT '', applied_revision TEXT NOT NULL DEFAULT '',
      plans TEXT NOT NULL DEFAULT '[]', last_seen INTEGER, provisioning_state TEXT NOT NULL DEFAULT 'unprovisioned'
    );
    CREATE TABLE IF NOT EXISTS credentials (
      id TEXT PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE, device_id TEXT NOT NULL REFERENCES devices(id),
      role TEXT NOT NULL, pairing_hash TEXT, pairing_until INTEGER, bound INTEGER NOT NULL,
      revoked INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS invites (
      code_hash TEXT PRIMARY KEY, device_id TEXT NOT NULL REFERENCES devices(id),
      role TEXT NOT NULL, expires_at INTEGER NOT NULL,
      request_hash TEXT, credential_id TEXT REFERENCES credentials(id)
    );
    CREATE TABLE IF NOT EXISTS events (
      device_id TEXT NOT NULL REFERENCES devices(id), id TEXT NOT NULL, at INTEGER NOT NULL, body TEXT NOT NULL,
      PRIMARY KEY(device_id,id)
    );
    CREATE TABLE IF NOT EXISTS samples (
      device_id TEXT NOT NULL REFERENCES devices(id), id TEXT NOT NULL, at INTEGER NOT NULL,
      metric TEXT NOT NULL, value REAL NOT NULL, body TEXT NOT NULL, PRIMARY KEY(device_id,id)
    );
    CREATE TABLE IF NOT EXISTS alerts (
      device_id TEXT NOT NULL REFERENCES devices(id), id TEXT NOT NULL, at INTEGER NOT NULL, body TEXT NOT NULL,
      PRIMARY KEY(device_id,id)
    );
    CREATE INDEX IF NOT EXISTS events_time ON events(device_id,at);
    CREATE INDEX IF NOT EXISTS samples_metric_time ON samples(device_id,metric,at);
    CREATE INDEX IF NOT EXISTS alerts_time ON alerts(device_id,at);
  `);
  return db;
}

export function hash(secret) { return createHash('sha256').update(secret).digest('hex'); }

export function issueCredential(db, device, role) {
  const id = randomUUID();
  const token = randomBytes(32).toString('base64url');
  const pairingCode = role === 'firmware' ? null : randomBytes(16).toString('base64url');
  const expires = pairingCode ? Date.now() + 24 * 60 * 60 * 1000 : null;
  db.prepare(`INSERT INTO credentials(id,token_hash,device_id,role,pairing_hash,pairing_until,bound)
    VALUES(?,?,?,?,?,?,?)`).run(id, hash(token), device, role, pairingCode && hash(pairingCode), expires, pairingCode ? 0 : 1);
  return { id, deviceId: device, role, token, pairingCode, pairingExpiresAt: expires ? new Date(expires).toISOString() : null };
}

export function transaction(db, operation) {
  db.exec('BEGIN IMMEDIATE');
  try {
    const result = operation();
    db.exec('COMMIT');
    return result;
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
}
