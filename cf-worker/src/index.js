// jcamptyz key server for Cloudflare Workers (same API as server/server.js).
// One Durable Object holds all data, so it survives restarts and needs no database setup.
const PUBLIC_KEY_B64 = 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuIJnFJHHlT2A0JuExzN3GUSGGau+oWFacsnu0G4v9KYWCiRImpFYQ72ifBlKyXYZN63e7ENgSU3JMfZdp6sRpw==';
const FREE_PUBLIC_KEY_B64 = 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE7at2GV89pf+xI3m4gERH1x+EtN/nC2kdNYTByyZCVXeJGAM2UMM+j6RXdonlVg9bTwVLqb+PZi1hdXv6B4pWcQ==';

const enc = new TextEncoder();
const b64ToBytes = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(s.length / 4) * 4, '=')), c => c.charCodeAt(0));
const importPub = b64 => crypto.subtle.importKey('spki', b64ToBytes(b64), { name: 'ECDSA', namedCurve: 'P-256' }, false, ['verify']);

// Java signs in DER; WebCrypto wants raw r||s (64 bytes).
function derToRaw(der) {
  if (der.length === 64) return der;
  if (der[0] !== 0x30) throw new Error('bad sig');
  let i = 2;
  if (der[1] & 0x80) i += der[1] & 0x7f;
  const part = () => {
    if (der[i] !== 0x02) throw new Error('bad sig');
    let len = der[i + 1]; i += 2;
    let v = der.slice(i, i + len); i += len;
    while (v.length > 32 && v[0] === 0) v = v.slice(1);
    const out = new Uint8Array(32); out.set(v, 32 - v.length);
    return out;
  };
  const r = part(), s = part();
  if (i !== der.length) throw new Error('bad sig');
  const raw = new Uint8Array(64); raw.set(r, 0); raw.set(s, 32);
  return raw;
}
async function verify(pub, data, sigBytes) {
  try { return await crypto.subtle.verify({ name: 'ECDSA', hash: 'SHA-256' }, pub, derToRaw(sigBytes), data); }
  catch (_) { return false; }
}
async function keyId(k) {
  const h = new Uint8Array(await crypto.subtle.digest('SHA-256', enc.encode(k.trim())));
  return [...h].map(b => b.toString(16).padStart(2, '0')).join('').slice(0, 16);
}
const today = () => new Date().toISOString().slice(0, 10).replace(/-/g, '');
const json = (code, obj) => new Response(typeof obj === 'string' ? obj : JSON.stringify(obj), {
  status: code, headers: { 'Content-Type': typeof obj === 'string' ? 'text/plain' : 'application/json', 'Cache-Control': 'no-store' }
});

export default {
  async fetch(req, env) {
    return env.KEYS.get(env.KEYS.idFromName('main')).fetch(req);
  }
};

export class KeyServer {
  constructor(state, env) {
    this.state = state; this.env = env;
    this.db = null; this.lastSave = 0; this.dirty = false;
    this.usedSigs = new Map(); this.hits = new Map(); this.hitsAt = 0;
    this.onlineMs = parseInt(env.ONLINE_SECONDS || '120', 10) * 1000;
    this.envRevoked = new Set((env.REVOKED_IDS || '').split(',').map(s => s.trim()).filter(Boolean));
    this.pubP = importPub(env.PUBLIC_KEY || PUBLIC_KEY_B64);
    this.freeP = importPub(env.FREE_PUBLIC_KEY || FREE_PUBLIC_KEY_B64);
  }

  async load() {
    if (this.db) return;
    this.db = (await this.state.storage.get('db')) || { seen: {}, revoked: {} };
    this.db.seen = this.db.seen || {}; this.db.revoked = this.db.revoked || {};
  }
  async save(force) {
    const now = Date.now();
    if (force || now - this.lastSave > 30000) { this.lastSave = now; this.dirty = false; await this.state.storage.put('db', this.db); }
    else this.dirty = true;
  }
  isRevoked(id) { return !!this.db.revoked[id] || this.envRevoked.has(id); }

  limited(req, max) {
    const now = Date.now();
    if (now - this.hitsAt > 60000) { this.hits.clear(); this.hitsAt = now; }
    const ip = (req.headers.get('cf-connecting-ip') || '?');
    const n = (this.hits.get(ip) || 0) + 1; this.hits.set(ip, n);
    return n > max;
  }

  async parseKey(k) {
    if (typeof k !== 'string') return null;
    k = k.trim();
    if (k.length > 600 || !k.startsWith('JC-')) return null;
    const dot = k.indexOf('.'); if (dot < 0) return null;
    try {
      const payload = b64ToBytes(k.slice(3, dot)), sig = b64ToBytes(k.slice(dot + 1));
      const mainOk = await verify(await this.pubP, payload, sig);
      const freeOk = !mainOk && await verify(await this.freeP, payload, sig);
      if (!mainOk && !freeOk) return null;
      const f = new TextDecoder().decode(payload).split('|');
      if (f.length !== 3) return null;
      if (freeOk && (f[0] !== 'free' || f[1] === '0')) return null;
      return { id: await keyId(k), name: f[0], exp: f[1], dev: f[2] };
    } catch (_) { return null; }
  }

  async ownerOk(req, body, pathname) {
    const ts = Number(req.headers.get('x-ts')), sig = req.headers.get('x-sig') || '';
    if (!ts || !sig || Math.abs(Date.now() - ts) > 60000 || this.usedSigs.has(sig)) return false;
    for (const [s, t] of this.usedSigs) if (t < Date.now() - 120000) this.usedSigs.delete(s);
    const ok = await verify(await this.pubP, enc.encode(`${ts}\n${req.method}\n${pathname}\n${body}`), b64ToBytes(sig));
    if (ok) this.usedSigs.set(sig, Date.now());
    return ok;
  }

  async heartbeat(body) {
    let j; try { j = JSON.parse(body); } catch (_) { return [400, { ok: false, message: 'Bad request.' }]; }
    const k = await this.parseKey(j.key);
    if (!k) return [400, { ok: false, revoked: false, message: 'Invalid key.' }];
    const device = String(j.device || '').replace(/[^0-9a-zA-Z]/g, '').slice(0, 32);
    if (!device) return [400, { ok: false, message: 'No device id.' }];
    if (k.dev !== '*' && k.dev !== device) return [200, { ok: false, revoked: false, message: 'This key is locked to a different phone.' }];
    const now = Date.now();
    const isNew = !this.db.seen[k.id] || !this.db.seen[k.id].devices[device];
    const e = this.db.seen[k.id] || (this.db.seen[k.id] = { name: k.name, exp: k.exp, dev: k.dev, firstSeen: now, lastSeen: 0, devices: {} });
    e.lastSeen = now;
    const d = e.devices[device] || (e.devices[device] = { first: now });
    d.last = now; d.version = String(j.version || '').slice(0, 16); d.playing = j.playing === true;
    await this.save(isNew);
    if (this.isRevoked(k.id)) return [200, { ok: false, revoked: true, message: 'This key was revoked by the owner.' }];
    if (k.exp !== '0' && today() > k.exp) return [200, { ok: false, revoked: false, message: 'This key expired on ' + k.exp + '.' }];
    return [200, { ok: true, revoked: false, message: 'ok' }];
  }

  listKeys() {
    const now = Date.now(), out = [];
    for (const [id, e] of Object.entries(this.db.seen)) {
      const devices = Object.entries(e.devices || {}).map(([did, d]) => ({
        id: did, lastSeen: d.last || 0, version: d.version || '', playing: !!d.playing, online: now - (d.last || 0) < this.onlineMs
      })).sort((a, b) => b.lastSeen - a.lastSeen);
      out.push({ id, name: e.name, exp: e.exp, dev: e.dev, firstSeen: e.firstSeen, lastSeen: e.lastSeen,
        revoked: this.isRevoked(id), online: devices.some(d => d.online), devices });
    }
    for (const id of [...Object.keys(this.db.revoked), ...this.envRevoked]) {
      if (!this.db.seen[id] && !out.some(o => o.id === id))
        out.push({ id, name: '(never used)', exp: '0', dev: '*', firstSeen: 0, lastSeen: 0, revoked: true, online: false, devices: [] });
    }
    return { now, onlineSeconds: this.onlineMs / 1000, keys: out.sort((a, b) => b.lastSeen - a.lastSeen) };
  }

  async setRevoked(body) {
    let j; try { j = JSON.parse(body); } catch (_) { return [400, { ok: false, message: 'Bad request.' }]; }
    const id = String(j.id || '');
    if (!/^[0-9a-f]{16}$/.test(id)) return [400, { ok: false, message: 'Bad id.' }];
    if (this.db.seen[id] && this.db.seen[id].name === 'owner') return [400, { ok: false, message: 'The owner key cannot be revoked.' }];
    if (j.revoked === true) this.db.revoked[id] = Date.now(); else delete this.db.revoked[id];
    await this.save(true);
    return [200, { ok: true, revoked: this.isRevoked(id), note: this.envRevoked.has(id) && j.revoked !== true ? 'Still revoked by the REVOKED_IDS setting.' : '' }];
  }

  async fetch(req) {
    try {
      await this.load();
      const p = new URL(req.url).pathname;
      if (req.method === 'GET' && (p === '/' || p === '/health')) return json(200, 'jcamptyz key server ok (cloudflare)');
      if (req.method === 'POST' && p === '/api/heartbeat') {
        if (this.limited(req, 120)) return json(429, { ok: false, message: 'Slow down.' });
        const body = await req.text(); if (body.length > 8192) return json(400, { ok: false, message: 'Bad request.' });
        const [c, o] = await this.heartbeat(body); return json(c, o);
      }
      if (p.startsWith('/api/admin/')) {
        if (this.limited(req, 60)) return json(429, { ok: false, message: 'Slow down.' });
        const body = req.method === 'POST' ? await req.text() : '';
        if (!(await this.ownerOk(req, body, p))) return json(401, { ok: false, message: 'Owner signature required.' });
        if (req.method === 'GET' && p === '/api/admin/keys') return json(200, this.listKeys());
        if (req.method === 'POST' && p === '/api/admin/revoke') { const [c, o] = await this.setRevoked(body); return json(c, o); }
      }
      return json(404, { ok: false, message: 'Not found.' });
    } catch (e) { return json(400, { ok: false, message: 'Bad request.' }); }
  }
    }
