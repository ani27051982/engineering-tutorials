/**
 * Wires the pieces together and, when run directly, starts the server.
 *
 *   PORT=8080 node src/index.js
 *   curl -s -XPOST 'localhost:8080/files/upload?name=notes.txt' -H 'X-User-Id: ana' \
 *        -H 'content-type: application/octet-stream' --data-binary @notes.txt
 *   curl -s localhost:8080/files/f1/versions -H 'X-User-Id: ana'
 *   curl -s localhost:8080/files/f1/content -H 'X-User-Id: ana'
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { BlockStore } from './blockstore.js';
import { systemClock } from './clock.js';
import { counterIds } from './errors.js';
import { FileService } from './files.js';
import { createServer } from './service.js';

export { BlockStore, HASH_PATTERN, sha256 } from './blockstore.js';
export { estimate as estimateCapacity } from './capacity.js';
export { BYTE_TABLE, DEFAULT_BLOCK_SIZE, RollingHash, WINDOW, cdcChunks, fixedChunks, split, windowHash } from './chunking.js';
export { ManualClock, systemClock } from './clock.js';
export { StorageError, counterIds, mulberry32, randomBytes } from './errors.js';
export { FileService, ROLES, conflictedCopyName, contentHash } from './files.js';
export { createHandler, createServer, storeContent } from './service.js';
export { DEFAULT_CHUNKING, HttpTransport, LocalTransport, SyncClient } from './sync.js';

/**
 * Builds a file service with in-memory metadata and block storage.
 * @param {object} [options]
 * @param {{now(): number}} [options.clock]
 * @param {() => string} [options.ids] file id source
 * @param {number} [options.maxBlockBytes]
 * @returns {FileService}
 */
export function buildApp({ clock = systemClock, ids = counterIds('f'), maxBlockBytes } = {}) {
  return new FileService({ clock, ids, blocks: new BlockStore(), ...(maxBlockBytes ? { maxBlockBytes } : {}) });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 8080);
  createServer(buildApp()).listen(port, () => console.log(`file-storage listening on :${port}`));
}
