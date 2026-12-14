// TV Remote bridge for iPhone (and any browser).
// iPhones can't open the LG TV's secure connection (its certificate is self-signed), so this small server
// on your PC serves the remote page and passes its messages on to the TV.
//   node bridge.mjs            -> http://<this PC's IP>:8790
// No packages needed: plain Node 18+.

import http from 'node:http';
import https from 'node:https';
import dgram from 'node:dgram';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const PORT = +(process.env.PORT || 8790);
const HERE = path.dirname(fileURLToPath(import.meta.url));
const WEB = path.resolve(HERE, '..', 'app', 'src', 'main', 'assets');   // same page the Android app uses

// Only ever talk to the TV's own ports on the local network, so this can't be used to reach anything else.
function allowedTarget(u) {
  try {
    const x = new URL(u);
    if (!['ws:', 'wss:', 'http:', 'https:'].includes(x.protocol)) return null;
    if (!['3000', '3001'].includes(x.port)) return null;
    const h = x.hostname;
    const priv = /^10\./.test(h) || /^192\.168\./.test(h) || /^172\.(1[6-9]|2\d|3[01])\./.test(h) || /^169\.254\./.test(h);
    return priv ? x : null;
  } catch { return null; }
}

// ---------------- minimal WebSocket (RFC 6455) ----------------
function encodeFrame(text, mask, opcode = 1) {
  const payload = Buffer.isBuffer(text) ? text : Buffer.from(text, 'utf8');
  const len = payload.length;
  const head = [0x80 | opcode];
  const m = mask ? 0x80 : 0;
  if (len < 126) head.push(m | len);
  else if (len < 65536) head.push(m | 126, len >> 8, len & 255);
  else { head.push(m | 127, 0, 0, 0, 0, (len >>> 24) & 255, (len >>> 16) & 255, (len >>> 8) & 255, len & 255); }
  if (!mask) return Buffer.concat([Buffer.from(head), payload]);
  const key = crypto.randomBytes(4), out = Buffer.alloc(len);
  for (let i = 0; i < len; i++) out[i] = payload[i] ^ key[i & 3];
  return Buffer.concat([Buffer.from(head), key, out]);
}

// Wraps a raw socket after the upgrade; calls onText(string) for each text message.
function wsConn(sock, mask, onText, onClose, initial) {
  let buf = Buffer.alloc(0), frag = [], closed = false, alive = true;
  try { sock.setKeepAlive(true, 15000); } catch {}
  const pingTimer = setInterval(() => {
    if (closed) return;
    if (!alive) return close();
    alive = false;
    try { sock.write(encodeFrame(Buffer.alloc(0), mask, 9)); } catch { close(); }
  }, 20000);
  const close = () => { if (closed) return; closed = true; clearInterval(pingTimer); try { sock.end(encodeFrame(Buffer.alloc(0), mask, 8)); } catch {} sock.destroy(); onClose(); };
  const feed = d => {
    alive = true;
    buf = Buffer.concat([buf, d]);
    for (;;) {
      if (buf.length < 2) return;
      const fin = buf[0] & 0x80, op = buf[0] & 0x0f, masked = buf[1] & 0x80;
      let len = buf[1] & 0x7f, off = 2;
      if (len === 126) { if (buf.length < 4) return; len = buf.readUInt16BE(2); off = 4; }
      else if (len === 127) { if (buf.length < 10) return; len = Number(buf.readBigUInt64BE(2)); off = 10; }
      const keyOff = off; if (masked) off += 4;
      if (buf.length < off + len) return;
      let data = buf.subarray(off, off + len);
      if (masked) { const k = buf.subarray(keyOff, keyOff + 4); data = Buffer.from(data.map((b, i) => b ^ k[i & 3])); }
      buf = buf.subarray(off + len);
      if (op === 8) return close();
      if (op === 9) { try { sock.write(encodeFrame(data, mask, 10)); } catch {} continue; }
      if (op === 10) continue;
      if (op === 1 || op === 2 || op === 0) {
        frag.push(data);
        if (fin) { const all = Buffer.concat(frag); frag = []; onText(all.toString('utf8')); }
      }
    }
  };
  sock.on('data', feed);
  if (initial && initial.length) setImmediate(() => feed(initial));
  sock.on('close', () => { if (!closed) { closed = true; clearInterval(pingTimer); onClose(); } });
  sock.on('error', () => {});
  return { send: t => { if (!closed) try { sock.write(encodeFrame(t, mask)); } catch {} }, close };
}

// Opens a WebSocket to the TV (accepting its self-signed certificate).
function connectTv(target, onOpen, onText, onClose) {
  const key = crypto.randomBytes(16).toString('base64');
  const lib = target.protocol === 'wss:' ? https : http;
  const req = lib.request({
    host: target.hostname, port: target.port, path: target.pathname + target.search, method: 'GET',
    rejectUnauthorized: false, timeout: 5000,
    headers: { Connection: 'Upgrade', Upgrade: 'websocket', 'Sec-WebSocket-Version': '13', 'Sec-WebSocket-Key': key },
  });
  let done = false;
  const fail = () => { if (!done) { done = true; onClose(); } };
  req.on('upgrade', (res, sock, head) => {
    done = true;
    onOpen(wsConn(sock, true, onText, onClose, head));
  });
  req.on('response', fail);
  req.on('error', fail);
  req.on('timeout', () => { req.destroy(); fail(); });
  req.end();
}

// ---------------- helpers: find TVs, wake, logos ----------------
function discover() {
  return new Promise(resolve => {
    const found = new Map(), sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    const sts = ['urn:lge-com:service:webos-second-screen:1', 'urn:schemas-upnp-org:device:MediaRenderer:1'];
    sock.on('message', async (msg, rinfo) => {
      const t = msg.toString();
      if (!/lge|webos|lg electronics/i.test(t) || found.has(rinfo.address)) return;
      found.set(rinfo.address, { ip: rinfo.address, name: `LG TV (${rinfo.address})` });
      const loc = (t.match(/^location:\s*(\S+)/im) || [])[1];
      if (loc) try {
        const r = await fetch(loc, { signal: AbortSignal.timeout(1500) });
        const n = (await r.text()).match(/<friendlyName>([^<]+)<\/friendlyName>/);
        if (n) found.get(rinfo.address).name = n[1].trim();
      } catch {}
    });
    sock.on('error', () => {});
    sock.bind(0, () => {
      for (let i = 0; i < 3; i++) setTimeout(() => sts.forEach(st => {
        const m = Buffer.from(`M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 2\r\nST: ${st}\r\n\r\n`);
        sock.send(m, 1900, '239.255.255.250');
      }), i * 500);
    });
    setTimeout(() => { try { sock.close(); } catch {} resolve([...found.values()]); }, 3200);
  });
}

function wake(mac, ip) {
  const hex = String(mac || '').replace(/[^0-9a-f]/gi, '');
  if (hex.length !== 12) throw new Error("That MAC address doesn't look right.");
  const m = Buffer.from(hex, 'hex'), pkt = Buffer.alloc(102, 0xff);
  for (let i = 6; i < 102; i += 6) m.copy(pkt, i);
  const s = dgram.createSocket('udp4');
  s.bind(() => {
    s.setBroadcast(true);
    const hosts = ['255.255.255.255'];
    if (/^\d+\.\d+\.\d+\.\d+$/.test(ip || '')) hosts.push(ip.replace(/\.\d+$/, '.255'), ip);
    for (const h of hosts) for (const p of [9, 7]) s.send(pkt, p, h);
    setTimeout(() => s.close(), 500);
  });
}

function proxyImage(target, res) {
  const lib = target.protocol === 'https:' ? https : http;
  const r = lib.get(target, { rejectUnauthorized: false, timeout: 5000 }, up => {
    if (up.statusCode !== 200) { res.writeHead(404); up.resume(); return res.end(); }
    res.writeHead(200, { 'Content-Type': up.headers['content-type'] || 'image/png', 'Cache-Control': 'max-age=86400' });
    up.pipe(res);
  });
  r.on('error', () => { if (!res.headersSent) res.writeHead(404); res.end(); });
  r.on('timeout', () => r.destroy());
}

// ---------------- web server ----------------
const TYPES = { '.html': 'text/html; charset=utf-8', '.png': 'image/png', '.webmanifest': 'application/manifest+json', '.js': 'text/javascript', '.svg': 'image/svg+xml' };
const server = http.createServer(async (req, res) => {
  const u = new URL(req.url, 'http://x');
  try {
    if (u.pathname === '/api/discover') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      return res.end(JSON.stringify(await discover()));
    }
    if (u.pathname === '/api/wake') {
      try { wake(u.searchParams.get('mac'), u.searchParams.get('ip')); res.writeHead(200); res.end('{"ok":true}'); }
      catch (e) { res.writeHead(400); res.end(JSON.stringify({ error: e.message })); }
      return;
    }
    if (u.pathname === '/api/img') {
      const t = allowedTarget(u.searchParams.get('url'));
      if (!t) { res.writeHead(403); return res.end(); }
      return proxyImage(t, res);
    }
    let p = decodeURIComponent(u.pathname);
    if (p === '/') p = '/index.html';
    const file = path.resolve(WEB, '.' + p);
    if (!file.startsWith(WEB + path.sep) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) { res.writeHead(404); return res.end('Not found'); }
    res.writeHead(200, { 'Content-Type': TYPES[path.extname(file)] || 'application/octet-stream', 'Cache-Control': 'no-cache' });
    fs.createReadStream(file).pipe(res);
  } catch (e) {
    res.writeHead(500); res.end(String(e.message));
  }
});

// /relay?url=wss://<tv>:3001 ... : the page's socket is passed through to the TV.
server.on('upgrade', (req, sock, head) => {
  const u = new URL(req.url, 'http://x');
  const target = u.pathname === '/relay' && allowedTarget(u.searchParams.get('url'));
  const key = req.headers['sec-websocket-key'];
  if (!target || !key) { sock.end('HTTP/1.1 403 Forbidden\r\n\r\n'); return; }
  const accept = crypto.createHash('sha1').update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
  sock.setNoDelay(true);
  let tv = null, queue = [], phone = null, ended = false;
  const end = () => { if (ended) return; ended = true; try { tv && tv.close(); } catch {} try { phone && phone.close(); } catch {} };
  connectTv(target, conn => {
    if (ended) return conn.close();
    tv = conn;
    sock.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
    phone = wsConn(sock, false, t => tv.send(t), end, head);
    queue.forEach(t => phone.send(t)); queue = [];
  }, t => { if (phone) phone.send(t); else queue.push(t); }, () => {
    if (!phone) { try { sock.end('HTTP/1.1 502 Bad Gateway\r\n\r\n'); } catch {} ended = true; } else end();
  });
  sock.on('error', () => {});
});

server.on('error', e => {
  if (e.code === 'EADDRINUSE') { console.log(`The bridge is already running (port ${PORT} is in use).`); process.exit(0); }
  throw e;
});
server.listen(PORT, '0.0.0.0', () => {
  const ips = Object.values(os.networkInterfaces()).flat().filter(i => i && i.family === 'IPv4' && !i.internal).map(i => i.address);
  console.log('\n  TV Remote bridge is running.\n');
  console.log('  On your iPhone, open Safari and go to:');
  ips.forEach(ip => console.log(`      http://${ip}:${PORT}`));
  console.log('\n  Then tap Share > Add to Home Screen. Keep this window open while you use the remote.\n');
});
