import { randomUUID } from 'node:crypto';
import { issueCredential, openStore, transaction } from './store.mjs';

const [command, target, ...options] = process.argv.slice(2);

function check(condition, message) {
  if (!condition) throw new Error(message);
}

function existingDevice(db, id) {
  check(db.prepare('SELECT id FROM devices WHERE id=?').get(id), 'Unknown device');
}

function execute(db) {
  if (command === 'create') {
    check(typeof target === 'string' && /^[a-zA-Z0-9_-]{1,64}$/.test(target), 'Device ID must contain only letters, numbers, _ or -');
    const timezone = options[0] && !options[0].startsWith('--') ? options.shift() : 'Asia/Shanghai';
    const auto = options.length === 1 && options[0] === '--enable-auto-dispense';
    check(options.length === 0 || auto, 'Unknown create option');
    new Intl.DateTimeFormat('en', { timeZone: timezone });
    return transaction(db, () => {
      db.prepare('INSERT INTO devices(id,timezone,auto_dispense,revision) VALUES(?,?,?,?)')
        .run(target, timezone, Number(auto), randomUUID());
      return ['tablet', 'family', 'firmware'].map(role => issueCredential(db, target, role));
    });
  }
  if (command === 'issue') {
    existingDevice(db, target);
    check(['tablet', 'family', 'firmware'].includes(options[0]) && options.length === 1, 'Role must be tablet, family or firmware');
    return issueCredential(db, target, options[0]);
  }
  if (command === 'revoke') {
    check(typeof target === 'string' && target.length > 0, 'Specify the credential ID');
    const result = db.prepare('UPDATE credentials SET revoked=1 WHERE id=?').run(target);
    check(result.changes === 1, 'Unknown credential ID');
    return { revoked: target };
  }
  if (command === 'alert') {
    existingDevice(db, target);
    const [level, ...parts] = options;
    const message = parts.join(' ').trim();
    check(['info', 'attention', 'urgent'].includes(level) && message.length > 0 && message.length <= 500, 'Provide info/attention/urgent and a message of at most 500 characters');
    const at = Date.now();
    const alert = { id: randomUUID(), at: new Date(at).toISOString(), level, message };
    db.prepare('INSERT INTO alerts(device_id,id,at,body) VALUES(?,?,?,?)').run(target, alert.id, at, JSON.stringify(alert));
    return { id: alert.id, deviceId: target };
  }
  throw new Error('Commands: create <device> [timezone] [--enable-auto-dispense] | issue <device> <role> | revoke <credential-id> | alert <device> <level> <message>');
}

let db;
try {
  db = openStore();
  console.log(JSON.stringify(execute(db), null, 2));
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
} finally {
  db?.close();
}
