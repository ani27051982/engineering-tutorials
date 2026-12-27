/**
 * The Drive API on HTTP (everything under /drive/). service.js routes here
 * and adds request ids, metrics and log lines around every request.
 *
 *   GET    /drive/namespaces                          namespaces the caller can sync, with cursors
 *   POST   /drive/namespaces                          {name} -> 201 a shared drive
 *   GET    /drive/quota                               the caller's quota
 *   GET    /drive/ns/:ns/snapshot                     full listing + cursor (first sync, or after 410)
 *   GET    /drive/journal?cursor=&limit=&minSeq=      entries after a cursor
 *   GET    /drive/notify?cursor=..&cursor=..&timeoutMs=  long poll -> {changed, timedOut}
 *   POST   /drive/ns/:ns/folders                      {parentId, name, onConflict} -> 201
 *   GET    /drive/ns/:ns/nodes/:id                    metadata, path, role
 *   PATCH  /drive/ns/:ns/nodes/:id                    {parentId?, name?, ifRev?} move / rename
 *   DELETE /drive/ns/:ns/nodes/:id                    to the trash
 *   POST   /drive/ns/:ns/nodes/:id/restore            out of the trash
 *   DELETE /drive/ns/:ns/nodes/:id/permanent          delete for good (owner)
 *   GET    /drive/ns/:ns/nodes/:id/children           folder listing
 *   GET    /drive/ns/:ns/nodes/:id/versions           version history
 *   GET    /drive/ns/:ns/nodes/:id/content?version=   bytes (ETag = content hash)
 *   GET    /drive/ns/:ns/nodes/:id/blocks/:hash       one block (permission checked)
 *   GET    /drive/ns/:ns/nodes/:id/comments           the comments (commenter and up)
 *   POST   /drive/ns/:ns/nodes/:id/comments           {text}
 *   GET    /drive/ns/:ns/nodes/:id/permissions        grants, own and inherited
 *   PUT    /drive/ns/:ns/nodes/:id/permissions/:user  {role}
 *   DELETE /drive/ns/:ns/nodes/:id/permissions/:user
 *   POST   /drive/ns/:ns/nodes/:id/links              {role} -> 201 {token}
 *   GET    /drive/links/:token                        metadata through a link (no identity needed)
 *   GET    /drive/links/:token/content                bytes, when the link is on a file
 *   GET    /drive/links/:token/children               listing, when the link is on a folder
 *   GET    /drive/links/:token/comments               the comments (commenter links)
 *   POST   /drive/links/:token/comments               {text} (commenter links)
 *   *      /drive/links/:token/nodes/:id[/...]        the same five for an item under the linked folder
 *   DELETE /drive/links/:token                        turn the link off
 *   POST   /drive/uploads                             start a resumable upload -> 201 status
 *   GET    /drive/uploads/:id                         status: which parts are missing
 *   PUT    /drive/uploads/:id/parts/:index            raw bytes of one block
 *   POST   /drive/uploads/:id/commit                  201 created / saved, 200 unchanged, 409 conflicted copy
 *   DELETE /drive/uploads/:id                         abort
 * @module drive-http
 *
 * @author Animesh Kumar Dubey
 */

import { StorageError } from './errors.js';
import { readBytes, readJson, sendBytes, sendJson } from './http-util.js';

/** Longest long poll a client may ask for. */
export const MAX_POLL_MS = 120_000;

/**
 * Route name for metrics labels: a fixed set, never the raw path.
 * @param {string[]} p path segments after "drive"
 * @param {string} method
 * @returns {string}
 */
/** table[key] for own keys only, so "constructor" or "__proto__" in a path is just unknown. */
export function pick(table, key, fallback) {
  return typeof key === 'string' && Object.hasOwn(table, key) ? table[key] : fallback;
}

export function driveRoute(p, method) {
  if (p[0] === 'uploads') {
    if (p.length === 1) return 'upload_start';
    if (p.length === 4 && p[2] === 'parts') return 'upload_part';
    if (p.length === 3 && p[2] === 'commit') return 'upload_commit';
    return method === 'DELETE' ? 'upload_abort' : 'upload_status';
  }
  if (p[0] === 'ns' && p[2] === 'nodes') {
    if (p.length === 4) return pick({ GET: 'stat', PATCH: 'move', DELETE: 'trash' }, method, 'node');
    // A fixed set of labels: a path segment never becomes a label value (no cardinality blow-up).
    return pick({ blocks: 'read_block', content: 'read_content', children: 'list', permissions: 'share', links: 'link', restore: 'restore', permanent: 'purge', versions: 'versions', comments: 'comment' }, p[4], 'node_other');
  }
  if (p[0] === 'ns') return p[2] === 'snapshot' ? 'snapshot' : 'folders';
  if (p[0] === 'links') return pick({ children: 'link_list', comments: 'link_comment' }, p[p[2] === 'nodes' ? 4 : 2], 'link_read');
  return pick({ journal: 'journal', notify: 'notify', namespaces: 'namespaces', quota: 'quota' }, p[0], 'drive_other');
}

function intParam(params, name, { min = 0, max = Number.MAX_SAFE_INTEGER } = {}) {
  const raw = params.get(name);
  if (raw === null) return undefined;
  if (!/^\d{1,12}$/.test(raw) || Number(raw) < min || Number(raw) > max) throw new StorageError(400, `"${name}" must be an integer from ${min} to ${max}`);
  return Number(raw);
}

function sendFile(req, res, file) {
  const etag = `"${file.contentHash}"`;
  if (req.headers['if-none-match'] === etag) {
    res.writeHead(304, { ETag: etag });
    return res.end();
  }
  return sendBytes(res, file.data, { ETag: etag, 'X-File-Version': String(file.version) });
}

/**
 * Handles /drive/links/:token and everything it opens: the linked item and,
 * when that is a folder, the items under it. The service checks every item
 * against the link, so an id from elsewhere in the drive is a 404.
 */
async function handleLink(drive, req, res, p, identity) {
  const method = req.method;
  const link = p[1];
  const { ns, nodeId } = drive.resolveLink(link);
  if (p.length === 2 && method === 'DELETE') {
    drive.removeLink(identity(), link);
    res.writeHead(204);
    return res.end();
  }
  const below = p[2] === 'nodes' && p.length >= 4;
  const id = below ? p[3] : nodeId;
  const rest = p.slice(below ? 4 : 2);
  if (rest.length === 0 && method === 'GET') return sendJson(res, 200, drive.stat(null, ns, id, { link }));
  if (rest.length === 1 && rest[0] === 'content' && method === 'GET') return sendFile(req, res, drive.readFile(null, ns, id, { link }));
  if (rest.length === 1 && rest[0] === 'children' && method === 'GET') return sendJson(res, 200, { children: drive.list(null, ns, id, { link }) });
  if (rest.length === 1 && rest[0] === 'comments' && method === 'GET') return sendJson(res, 200, { comments: drive.comments(null, ns, id, { link }) });
  if (rest.length === 1 && rest[0] === 'comments' && method === 'POST') {
    // Signed in, the comment carries the name; without an identity it is "anonymous".
    const user = req.headers['x-user-id'] === undefined ? null : identity();
    return sendJson(res, 201, drive.comment(user, ns, id, (await readJson(req)).text, { link }));
  }
  throw new StorageError(405, 'method not allowed');
}

/**
 * Handles one /drive request.
 * @param {import('./drive.js').DriveService} drive
 * @param {import('node:http').IncomingMessage} req
 * @param {import('node:http').ServerResponse} res
 * @param {URL} url
 * @param {string[]} p path segments after "drive"
 * @param {() => string} identity returns the caller (throws 401)
 */
export async function handleDrive(drive, req, res, url, p, identity) {
  const method = req.method;
  const q = url.searchParams;

  if (p[0] === 'links' && p.length >= 2) return handleLink(drive, req, res, p, identity);

  const user = identity();
  drive.ensureUser(user); // the account (its "My Drive" namespace) exists from the first request
  if (p.length === 1 && p[0] === 'namespaces') {
    if (method === 'GET') return sendJson(res, 200, { namespaces: drive.namespacesOf(user) });
    if (method === 'POST') return sendJson(res, 201, drive.createSharedDrive(user, (await readJson(req)).name));
    throw new StorageError(405, 'use GET or POST');
  }
  if (p.length === 1 && p[0] === 'quota' && method === 'GET') {
    return sendJson(res, 200, drive.quota.get(user));
  }
  if (p.length === 1 && p[0] === 'journal' && method === 'GET') {
    const minSeq = intParam(q, 'minSeq');
    return sendJson(res, 200, drive.journal(user, q.get('cursor'), { limit: intParam(q, 'limit', { min: 1, max: 2000 }) ?? 500, ...(minSeq !== undefined ? { minSeq } : {}) }));
  }
  if (p.length === 1 && p[0] === 'notify' && method === 'GET') {
    const timeoutMs = intParam(q, 'timeoutMs', { min: 1, max: MAX_POLL_MS }) ?? 30_000;
    // Stop waiting if the client hangs up; otherwise idle waits would pile up.
    const ac = new AbortController();
    res.on('close', () => {
      if (!res.writableEnded) ac.abort();
    });
    const result = await drive.waitForChanges(user, q.getAll('cursor'), timeoutMs, { device: req.headers['x-device-id']?.slice(0, 64), signal: ac.signal });
    if (ac.signal.aborted) return undefined;
    return sendJson(res, 200, result);
  }

  if (p[0] === 'uploads') {
    if (p.length === 1 && method === 'POST') return sendJson(res, 201, drive.startUpload(user, await readJson(req)));
    const id = p[1];
    if (p.length === 2 && method === 'GET') return sendJson(res, 200, drive.uploadStatus(user, id));
    if (p.length === 2 && method === 'DELETE') {
      drive.abortUpload(user, id);
      res.writeHead(204);
      return res.end();
    }
    if (p.length === 4 && p[2] === 'parts' && method === 'PUT') {
      if (!/^\d{1,6}$/.test(p[3])) throw new StorageError(400, 'part index must be an integer');
      return sendJson(res, 200, drive.putPart(user, id, Number(p[3]), await readBytes(req, drive.maxBlockBytes)));
    }
    if (p.length === 3 && p[2] === 'commit' && method === 'POST') {
      const r = drive.commitUpload(user, id);
      return sendJson(res, r.status === 'conflict' ? 409 : r.status === 'unchanged' ? 200 : 201, r);
    }
    throw new StorageError(405, 'method not allowed');
  }

  if (p[0] === 'ns' && p.length >= 3) {
    const ns = p[1];
    if (p.length === 3 && p[2] === 'snapshot' && method === 'GET') return sendJson(res, 200, drive.snapshot(user, ns));
    if (p.length === 3 && p[2] === 'folders' && method === 'POST') {
      const { parentId, name, onConflict } = await readJson(req);
      return sendJson(res, 201, drive.mkdir(user, ns, parentId, name, { onConflict }));
    }
    if (p[2] === 'nodes' && p.length >= 4) {
      const id = p[3];
      if (p.length === 4) {
        if (method === 'GET') return sendJson(res, 200, drive.stat(user, ns, id));
        if (method === 'PATCH') {
          const { parentId, name, ifRev } = await readJson(req);
          return sendJson(res, 200, drive.move(user, ns, id, { parentId, name, ifRev }));
        }
        if (method === 'DELETE') return sendJson(res, 200, drive.trash(user, ns, id));
        throw new StorageError(405, 'use GET, PATCH or DELETE');
      }
      const sub = p[4];
      if (p.length === 5 && sub === 'restore' && method === 'POST') return sendJson(res, 200, drive.restore(user, ns, id));
      if (p.length === 5 && sub === 'permanent' && method === 'DELETE') return sendJson(res, 200, drive.purge(user, ns, id));
      if (p.length === 5 && sub === 'children' && method === 'GET') return sendJson(res, 200, { children: drive.list(user, ns, id) });
      if (p.length === 5 && sub === 'versions' && method === 'GET') return sendJson(res, 200, { versions: drive.versions(user, ns, id) });
      if (p.length === 5 && sub === 'content' && method === 'GET') return sendFile(req, res, drive.readFile(user, ns, id, { version: intParam(q, 'version', { min: 1 }) }));
      if (p.length === 6 && sub === 'blocks' && method === 'GET') {
        return sendBytes(res, drive.readBlock(user, ns, id, p[5]), { 'Cache-Control': 'private, max-age=31536000, immutable', ETag: `"${p[5]}"` });
      }
      if (p.length === 5 && sub === 'comments' && method === 'GET') return sendJson(res, 200, { comments: drive.comments(user, ns, id) });
      if (p.length === 5 && sub === 'comments' && method === 'POST') return sendJson(res, 201, drive.comment(user, ns, id, (await readJson(req)).text));
      if (p.length === 5 && sub === 'permissions' && method === 'GET') return sendJson(res, 200, { grants: drive.grants(user, ns, id) });
      if (p.length === 6 && sub === 'permissions') {
        if (method === 'PUT') return sendJson(res, 200, { grants: drive.share(user, ns, id, p[5], (await readJson(req)).role) });
        if (method === 'DELETE') return sendJson(res, 200, { grants: drive.unshare(user, ns, id, p[5]) });
      }
      if (p.length === 5 && sub === 'links' && method === 'POST') return sendJson(res, 201, drive.createLink(user, ns, id, (await readJson(req)).role ?? 'viewer'));
      throw new StorageError(405, 'method not allowed');
    }
  }
  throw new StorageError(404, 'not found');
}
