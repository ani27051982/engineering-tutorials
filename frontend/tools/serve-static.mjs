// Tiny static file server for the built single-page apps (Angular, React).
//
// Usage: node frontend/tools/serve-static.mjs <build-dir> [port]
//
// Why not `npx serve`? The e2e suite runs every app the same way and must not
// download anything at test time. Unknown paths without a file extension fall
// back to index.html, which is what client-side routing needs; unknown files
// with an extension (a missing /api/x.json) are a real 404.
//
// Author: Animesh Kumar Dubey
import { createServer } from 'node:http';
import { readFile, stat } from 'node:fs/promises';
import { extname, join, normalize, resolve } from 'node:path';

const root = resolve(process.argv[2] || '.');
const port = Number(process.argv[3] || process.env.PORT || 4400);
const types = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.mjs': 'text/javascript',
  '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.ico': 'image/x-icon',
  '.png': 'image/png', '.woff2': 'font/woff2', '.txt': 'text/plain', '.map': 'application/json',
};

async function fileFor(urlPath) {
  // normalize() + the startsWith check stop "/../" from escaping the root.
  const candidate = join(root, normalize(decodeURIComponent(urlPath)));
  if (!candidate.startsWith(root)) return null;
  try {
    const info = await stat(candidate);
    if (info.isFile()) return candidate;
    if (info.isDirectory()) return fileFor(join(urlPath, 'index.html'));
  } catch {
    // fall through
  }
  return null;
}

createServer(async (req, res) => {
  let urlPath, file;
  try {
    urlPath = new URL(`http://localhost${req.url}`).pathname;
    file = await fileFor(urlPath);
  } catch {
    // A path that cannot be parsed or decoded ("/%"). Left uncaught, one such
    // request would end the whole process.
    res.writeHead(400, { 'content-type': 'text/plain' }).end('Bad request');
    return;
  }
  if (!file && !extname(urlPath)) file = join(root, 'index.html');
  if (!file) {
    res.writeHead(404, { 'content-type': 'text/plain' }).end('Not found');
    return;
  }
  try {
    const body = await readFile(file);
    res.writeHead(200, { 'content-type': types[extname(file)] || 'application/octet-stream' }).end(body);
  } catch {
    res.writeHead(404, { 'content-type': 'text/plain' }).end('Not found');
  }
}).listen(port, () => console.log(`serving ${root} on http://localhost:${port}`));
