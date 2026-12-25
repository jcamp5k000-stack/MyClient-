'use strict';
/**
 * jcamptyz key server. Zero dependencies (Node 18+).
 *
 *  - Apps send a heartbeat every ~45 s with their key. The server checks the key's signature with the SAME public
 *    key that is inside the app, so nobody can make up keys, and records who is online.
 *  - The owner's phone manages it (list keys, revoke / restore) by SIGNING each request with the private key it
 *    already holds for making keys. There is no admin password or token anywhere to leak.
 *  - Data lives in one JSON file. Revoked key ids can also be listed in the REVOKED_IDS env var as a backup,
 *    because some free hosts wipe the disk on restart.
 */
const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const PORT = parseInt(process.env.PORT || '8080', 10);
const DATA_FILE = process.env.DATA_FILE || path.join(__dirname, 'data.json');
const ONLINE_MS = parseInt(process.env.ONLINE_SECONDS || '120', 10) * 1000;
// Same value as License.PUBLIC_KEY in the app (X.509 / base64). Override with the PUBLIC_KEY env var if you ever rotate it.
const PUBLIC_KEY_B64 = process.env.PUBLIC_KEY ||
  'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuIJnFJHHlT2A0JuExzN3GUSGGau+oWFacsnu0G4v9KYWCiRImpFYQ72ifBlKyXYZN63e7ENgSU3JMfZdp6sRpw==';
const PUB = crypto.createPublicKey({ key: Buffer.from(PUBLIC_KEY_B64, 'base64'), format: 'der', type: 'spki' });
const FREE_PUBLIC_KEY_B64 = process.env.FREE_PUBLIC_KEY || 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGB8M32EZGD8DPa3AcCmjWJEj0Z5Gotgm5CnqSBUhCSi0V9BPcdVgAtU8YgX8k7P254+xF0tQSytv0RaieiG1BQ==';
const FREE_PUB = crypto.createPublicKey({ key: Buffer.from(FREE_PUBLIC_KEY_B64, 'base64'), format: 'der', type: 'spki' });
const ENV_REVOKED = new Set((process.env.REVOKED_IDS || '').split(',').map(s => s.trim()).filter(Boolean));

// ---------------------------------------------------------------- storage
let db = { seen: {}, revoked: {} };
try {
  const d = JSON.parse(fs.readFileSync(DATA_FILE, 'utf8'));
  db = { seen: d.seen || {}, revoked: d.revoked || {} };
} catch (_) { /* first run */ }

let dirty = false;
function save() { dirty = true; }
setInterval(() => {
  if (!dirty) return;
  dirty = false;
  try {
    const tmp = DATA_FILE + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify(db));
    fs.renameSync(tmp, DATA_FILE);
  } catch (e) { console.error('could not save data:', e.message); }
}, 3000);

const isRevoked = id => !!db.revoked[id] || ENV_REVOKED.has(id);

// ---------------------------------------------------------------- keys
function keyId(k) { return crypto.createHash('sha256').update(k.trim(), 'utf8').digest('hex').slice(0, 16); }
function today() { return new Date().toISOString().slice(0, 10).replace(/-/g, ''); }

/** Returns {id,name,exp,dev} when the key is genuine (signed by the owner), otherwise null. */
function parseKey(k) {
  if (typeof k !== 'string') return null;
  k = k.trim();
  if (k.length > 600 || !k.startsWith('JC-')) return null;
  const dot = k.indexOf('.');
  if (dot < 0) return null;
  try {
    const payload = Buffer.from(k.slice(3, dot), 'base64url');
    const sig = Buffer.from(k.slice(dot + 1), 'base64url');
    const mainOk = crypto.verify('sha256', payload, PUB, sig);
    const freeOk = !mainOk && crypto.verify('sha256', payload, FREE_PUB, sig);
    if (!mainOk && !freeOk) return null;
    const f = payload.toString('utf8').split('|');
    if (f.length !== 3) return null;
    if (freeOk && (f[0] !== 'free' || f[1] === '0')) return null;
    return { id: keyId(k), name: f[0], exp: f[1], dev: f[2] };
  } catch (_) { return null; }
}

// ---------------------------------------------------------------- owner requests (signed)
const usedSigs = new Map();
setInterval(() => {
  const cutoff = Date.now() - 120000;
  for (const [s, t] of usedSigs) if (t < cutoff) usedSigs.delete(s);
}, 30000);

function ownerOk(req, body, pathname) {
  const ts = Number(req.headers['x-ts']);
  const sig = String(req.headers['x-sig'] || '');
  if (!ts || !sig || Math.abs(Date.now() - ts) > 60000 || usedSigs.has(sig)) return false;
  let ok = false;
  try {
    ok = crypto.verify('sha256', Buffer.from(`${ts}\n${req.method}\n${pathname}\n${body}`, 'utf8'), PUB, Buffer.from(sig, 'base64url'));
  } catch (_) { ok = false; }
  if (ok) usedSigs.set(sig, Date.now());
  return ok;
}

// ---------------------------------------------------------------- tiny rate limit (per IP, per minute)
const hits = new Map();
setInterval(() => hits.clear(), 60000);
function limited(req, max) {
  const ip = String(req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();
  const n = (hits.get(ip) || 0) + 1;
  hits.set(ip, n);
  return n > max;
}

// ---------------------------------------------------------------- http
function send(res, code, obj) {
  const s = typeof obj === 'string' ? obj : JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': typeof obj === 'string' ? 'text/plain' : 'application/json', 'Cache-Control': 'no-store' });
  res.end(s);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let b = '';
    req.on('data', c => { b += c; if (b.length > 8192) { reject(new Error('too big')); req.destroy(); } });
    req.on('end', () => resolve(b));
    req.on('error', reject);
  });
}

function heartbeat(body) {
  let j; try { j = JSON.parse(body); } catch (_) { return [400, { ok: false, message: 'Bad request.' }]; }
  const k = parseKey(j.key);
  if (!k) return [400, { ok: false, revoked: false, message: 'Invalid key.' }];
  const device = String(j.device || '').replace(/[^0-9a-zA-Z]/g, '').slice(0, 32);
  if (!device) return [400, { ok: false, message: 'No device id.' }];
  if (k.dev !== '*' && k.dev !== device) return [200, { ok: false, revoked: false, message: 'This key is locked to a different phone.' }];

  const now = Date.now();
  const e = db.seen[k.id] || (db.seen[k.id] = { name: k.name, exp: k.exp, dev: k.dev, firstSeen: now, lastSeen: 0, devices: {} });
  e.lastSeen = now;
  const d = e.devices[device] || (e.devices[device] = { first: now });
  d.last = now;
  d.version = String(j.version || '').slice(0, 16);
  d.playing = j.playing === true;
  save();

  if (isRevoked(k.id)) return [200, { ok: false, revoked: true, message: 'This key was revoked by the owner.' }];
  if (k.exp !== '0' && today() > k.exp) return [200, { ok: false, revoked: false, message: 'This key expired on ' + k.exp + '.' }];
  return [200, { ok: true, revoked: false, message: 'ok' }];
}

function listKeys() {
  const now = Date.now();
  const out = [];
  for (const [id, e] of Object.entries(db.seen)) {
    const devices = Object.entries(e.devices || {}).map(([did, d]) => ({
      id: did, lastSeen: d.last || 0, version: d.version || '', playing: !!d.playing, online: now - (d.last || 0) < ONLINE_MS
    })).sort((a, b) => b.lastSeen - a.lastSeen);
    out.push({
      id, name: e.name, exp: e.exp, dev: e.dev, firstSeen: e.firstSeen, lastSeen: e.lastSeen,
      revoked: isRevoked(id), online: devices.some(d => d.online), devices
    });
  }
  // revoked ids that never showed up
  for (const id of [...Object.keys(db.revoked), ...ENV_REVOKED]) {
    if (!db.seen[id] && !out.some(o => o.id === id)) {
      out.push({ id, name: '(never used)', exp: '0', dev: '*', firstSeen: 0, lastSeen: 0, revoked: true, online: false, devices: [] });
    }
  }
  return { now, onlineSeconds: ONLINE_MS / 1000, keys: out.sort((a, b) => b.lastSeen - a.lastSeen) };
}

function setRevoked(body) {
  let j; try { j = JSON.parse(body); } catch (_) { return [400, { ok: false, message: 'Bad request.' }]; }
  const id = String(j.id || '');
  if (!/^[0-9a-f]{16}$/.test(id)) return [400, { ok: false, message: 'Bad id.' }];
  if (db.seen[id] && db.seen[id].name === 'owner') return [400, { ok: false, message: 'The owner key cannot be revoked.' }];
  if (j.revoked === true) db.revoked[id] = Date.now(); else delete db.revoked[id];
  save();
  return [200, { ok: true, revoked: isRevoked(id), note: ENV_REVOKED.has(id) && j.revoked !== true ? 'Still revoked by the REVOKED_IDS setting.' : '' }];
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://x');
    const p = url.pathname;
    if (req.method === 'GET' && (p === '/' || p === '/health')) return send(res, 200, 'jcamptyz key server ok');

    if (req.method === 'POST' && p === '/api/heartbeat') {
      if (limited(req, 120)) return send(res, 429, { ok: false, message: 'Slow down.' });
      const [code, obj] = heartbeat(await readBody(req));
      return send(res, code, obj);
    }

    if (p.startsWith('/api/admin/')) {
      if (limited(req, 60)) return send(res, 429, { ok: false, message: 'Slow down.' });
      const body = req.method === 'POST' ? await readBody(req) : '';
      if (!ownerOk(req, body, p)) return send(res, 401, { ok: false, message: 'Owner signature required.' });
      if (req.method === 'GET' && p === '/api/admin/keys') return send(res, 200, listKeys());
      if (req.method === 'POST' && p === '/api/admin/revoke') { const [c, o] = setRevoked(body); return send(res, c, o); }
    }
    send(res, 404, { ok: false, message: 'Not found.' });
  } catch (e) {
    send(res, 400, { ok: false, message: 'Bad request.' });
  }
});

server.listen(PORT, () => console.log('jcamptyz key server on :' + PORT));
