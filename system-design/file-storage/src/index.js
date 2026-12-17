/**
 * Wires the pieces together and, when run directly, starts the server.
 *
 *   PORT=18018 node src/index.js
 *   curl -s -XPOST 'localhost:18018/files/upload?name=notes.txt' -H 'X-User-Id: ana' \
 *        -H 'content-type: application/octet-stream' --data-binary @notes.txt
 *   curl -s localhost:18018/files/f1/versions -H 'X-User-Id: ana'
 *   curl -s localhost:18018/drive/namespaces -H 'X-User-Id: ana'
 *   curl -s localhost:18018/metrics
 *
 * Two wirings:
 * - buildApp: the basic lesson (examples 1 to 5): one FileService with an
 *   in-memory block store, served under /files and /blocks.
 * - buildDrive: the Drive-style service at scale (sharded metadata,
 *   resumable uploads, sharing, quotas, journals, notifications), served
 *   under /drive. `make run` starts both on one server, with metrics, JSON
 *   logs and a garbage-collection timer.
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { BlockStore } from './blockstore.js';
import { systemClock } from './clock.js';
import { DriveService } from './drive.js';
import { counterIds } from './errors.js';
import { FileService } from './files.js';
import { createLogger, silentLogger } from './log.js';
import { MetadataCluster } from './metadata.js';
import { Registry } from './metrics.js';
import { QuotaService } from './quota.js';
import { createServer } from './service.js';

export { BlockStore, HASH_PATTERN, sha256 } from './blockstore.js';
export { estimate as estimateCapacity } from './capacity.js';
export { BYTE_TABLE, DEFAULT_BLOCK_SIZE, RollingHash, WINDOW, cdcChunks, fixedChunks, split, windowHash } from './chunking.js';
export { ManualClock, systemClock } from './clock.js';
export { StorageError, counterIds, mulberry32, randomBytes } from './errors.js';
export { FileService, ROLES, conflictedCopyName, contentHash } from './files.js';
export { createHandler, createServer, storeContent } from './service.js';
export { DEFAULT_CHUNKING, HttpTransport, LocalTransport, SyncClient } from './sync.js';
export { DriveService, formatCursor, parseCursor, userNamespace } from './drive.js';
export { DriveClient, HttpDriveTransport, LocalDriveTransport } from './drive-client.js';
export { DurableBlockStore, ErasureCode, Replication, durabilityMath } from './durability.js';
export { HashRing, MetadataCluster } from './metadata.js';
export { Namespace, ROLE_RANK, ROOT } from './namespace.js';
export { Notifier } from './notify.js';
export { QuotaService } from './quota.js';
export { Registry } from './metrics.js';

/** The run port of this lesson (`make run`, `make run-all`). */
export const DEFAULT_PORT = 18018;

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

/**
 * Builds the basic file service and the Drive service, sharing one metrics
 * registry (the HTTP server serves both).
 * @param {object} [options]
 * @param {{now(): number}} [options.clock]
 * @param {number} [options.shards=4] metadata shards
 * @param {number} [options.followers=2] followers per shard
 * @param {number} [options.quotaBytes] per-user quota
 * @param {object} [options.logger]
 * @param {object} [options.blocks] block store for the Drive service (default: a BlockStore)
 * @param {() => string} [options.linkTokens]
 * @param {number} [options.uploadTtlMs]
 * @param {number} [options.gcGraceMs]
 * @param {number} [options.gcEveryMs=0] > 0: expire uploads and collect garbage on a timer
 * @returns {{files: FileService, drive: DriveService, metrics: Registry, logger: object, stop: () => void}}
 */
export function buildDrive({
  clock = systemClock, shards = 4, followers = 2, quotaBytes, logger = silentLogger, blocks, linkTokens, uploadTtlMs, gcGraceMs, gcEveryMs = 0,
} = {}) {
  const metrics = new Registry();
  const store = blocks ?? new BlockStore({ clock });
  const drive = new DriveService({
    clock, blocks: store, cluster: new MetadataCluster({ shards, followers, clock, blocks: store }),
    quota: new QuotaService(quotaBytes ? { defaultLimit: quotaBytes } : {}), metrics, logger,
    ...(linkTokens ? { linkTokens } : {}), ...(uploadTtlMs ? { uploadTtlMs } : {}), ...(gcGraceMs !== undefined ? { gcGraceMs } : {}),
  });
  const files = buildApp({ clock });
  let timer = null;
  if (gcEveryMs > 0) {
    timer = setInterval(() => {
      const r = drive.collectGarbage();
      if (r.expired || r.blocksCollected) logger.info('garbage collected', r);
    }, gcEveryMs);
    timer.unref();
  }
  return { files, drive, metrics, logger, stop: () => timer && clearInterval(timer) };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? DEFAULT_PORT);
  const logger = createLogger({ base: { service: 'file-storage' } });
  const { files, drive, metrics } = buildDrive({ logger, gcEveryMs: 60_000 });
  createServer(files, { drive, metrics, logger }).listen(port, () => logger.info('listening', { port }));
}
