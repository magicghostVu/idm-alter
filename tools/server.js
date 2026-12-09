// Test server for manual/native checks: HTTP/1.1, Range, per-request throttle, optional REQUIRE_AUTH and REQUIRE_COOKIE env. Usage: node server.js <file> [port=8099] [MB/s=4]
const http = require('http'), fs = require('fs');
const file = process.argv[2], port = +(process.argv[3] || 8099), rate = +(process.argv[4] || 4) * 1e6; // bytes/s per request
const size = fs.statSync(file).size;
let activeReq = 0, maxReq = 0, conns = 0, maxConns = 0;
const needAuth = process.env.REQUIRE_AUTH; // e.g. "Bearer secret": other Authorization values get 401
const needCookie = process.env.REQUIRE_COOKIE; // e.g. "sid=1": 401 unless the Cookie header contains it
const srv = http.createServer((req, res) => {
  const range = req.headers['range'];
  console.log(`${req.method} ${req.url} range=${range || '-'} auth=${req.headers['authorization'] || '-'} cookie=${req.headers['cookie'] || '-'}`);
  if (needAuth && req.headers['authorization'] !== needAuth) { res.writeHead(401); return res.end(); }
  if (needCookie && !(req.headers['cookie'] || '').includes(needCookie)) { res.writeHead(401); return res.end(); }
  let start = 0, end = size - 1, status = 200;
  if (range) {
    const m = /^bytes=(\d+)-(\d*)$/.exec(range);
    if (!m) { res.writeHead(416); return res.end(); }
    start = +m[1]; end = m[2] ? Math.min(+m[2], size - 1) : size - 1; status = 206;
  }
  const h = { 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1, 'Content-Type': 'application/octet-stream', 'ETag': '"spike"' };
  if (status === 206) h['Content-Range'] = `bytes ${start}-${end}/${size}`;
  res.writeHead(status, h);
  if (req.method === 'HEAD') return res.end();
  activeReq++; maxReq = Math.max(maxReq, activeReq);
  const stream = fs.createReadStream(file, { start, end, highWaterMark: 64 * 1024 });
  const tick = 20; // ms
  const perTick = rate * tick / 1000;
  let sent = 0, t0 = Date.now();
  stream.on('data', c => {
    res.write(c); sent += c.length;
    const wait = sent / rate * 1000 - (Date.now() - t0);
    if (wait > 0) { stream.pause(); setTimeout(() => stream.resume(), wait); }
  });
  stream.on('end', () => res.end());
  const done = () => { activeReq--; };
  res.on('close', done);
});
srv.on('connection', s => { conns++; maxConns = Math.max(maxConns, conns); s.on('close', () => conns--); });
srv.listen(port, () => console.log(`serving ${file} (${size} bytes) on :${port}, ${rate / 1e6} MB/s per request`));
setInterval(() => console.log(`SERVER STATS activeReq=${activeReq} maxReq=${maxReq} conns=${conns} maxConns=${maxConns}`), 2000).unref();
