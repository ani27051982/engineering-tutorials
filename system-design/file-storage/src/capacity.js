/**
 * Back-of-the-envelope capacity estimate for a file storage and sync
 * service, as code so the numbers in the README are reproducible (and
 * pinned by a golden file). Every input is an assumption, stated in the
 * README.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

const SECONDS_PER_DAY = 86_400;

/**
 * @param {object} [input]
 * @param {number} [input.users=100e6] registered users
 * @param {number} [input.activeFraction=0.2] share of users active on a given day
 * @param {number} [input.gbPerUser=2] average stored data per user (logical, before replication)
 * @param {number} [input.filesPerUser=1000] average number of files per user
 * @param {number} [input.savesPerActiveUserPerDay=10] new files or edits per active user per day
 * @param {number} [input.averageFileMB=2] average size of a saved file
 * @param {number} [input.editShare=0.5] share of saves that edit an existing file (the rest are new files)
 * @param {number} [input.changedFraction=0.1] share of an edited file's blocks that actually change
 * @param {number} [input.replication=3] copies of every block
 * @param {number} [input.blockMB=4] block size used for the block count
 * @param {number} [input.bytesPerFileRecord=500] metadata per file (name, ACL, version list head)
 * @param {number} [input.bytesPerBlockRecord=100] block index entry (hash, location, refcount)
 * @param {number} [input.peakFactor=3] peak traffic over the daily average
 * @returns {object} rounded estimates
 */
export function estimate({
  users = 100e6, activeFraction = 0.2, gbPerUser = 2, filesPerUser = 1000, savesPerActiveUserPerDay = 10,
  averageFileMB = 2, editShare = 0.5, changedFraction = 0.1, replication = 3, blockMB = 4,
  bytesPerFileRecord = 500, bytesPerBlockRecord = 100, peakFactor = 3,
} = {}) {
  const activeUsers = users * activeFraction;
  const savesPerDay = activeUsers * savesPerActiveUserPerDay;
  const savesPerSecond = savesPerDay / SECONDS_PER_DAY;
  const fullUploadBytesPerDay = savesPerDay * averageFileMB * 1e6;
  // Delta sync: a new file uploads everything, an edit only its changed blocks.
  const deltaUploadBytesPerDay = fullUploadBytesPerDay * ((1 - editShare) + editShare * changedFraction);
  const logicalBytes = users * gbPerUser * 1e9;
  return {
    activeUsers,
    savesPerSecond: Math.round(savesPerSecond),
    peakSavesPerSecond: Math.round(savesPerSecond * peakFactor),
    uploadTBPerDayFull: Math.round(fullUploadBytesPerDay / 1e12),
    uploadTBPerDayDelta: Math.round(deltaUploadBytesPerDay / 1e12),
    ingressGbpsDelta: Math.round((deltaUploadBytesPerDay * 8) / SECONDS_PER_DAY / 1e9),
    logicalPB: Math.round(logicalBytes / 1e15),
    rawPB: Math.round((logicalBytes * replication) / 1e15),
    blocksBillions: Math.round(logicalBytes / (blockMB * 1e6) / 1e9),
    fileMetadataTB: Math.round((users * filesPerUser * bytesPerFileRecord) / 1e12),
    blockIndexTB: Math.round(((logicalBytes / (blockMB * 1e6)) * bytesPerBlockRecord) / 1e12),
  };
}

/**
 * Drive-scale capacity plan: storage with replication for hot data and
 * erasure coding for the rest, uploads, metadata QPS, shards and
 * notification servers, at today's size and at 10x and 100x users. The
 * per-unit numbers (QPS per metadata shard, connections per notification
 * server) are planning assumptions stated in the README.
 * @param {object} [input]
 * @param {number} [input.users=10e6] registered users at 1x (100x is Drive scale, 1 billion)
 * @param {number} [input.dailyActiveFraction=0.3] share active on a day
 * @param {number} [input.filesPerUser=2000] files (and folders) per user
 * @param {number} [input.gbPerUser=8] logical bytes per user, in GB
 * @param {number} [input.dedupSaving=0.25] share of logical bytes removed by block de-duplication
 * @param {number} [input.hotFraction=0.1] share of stored bytes kept as 3 replicas (recently written, hot)
 * @param {number} [input.ecOverhead=1.5] raw bytes per logical byte under 6+3 erasure coding
 * @param {number} [input.uploadMBPerActiveUserPerDay=40] bytes uploaded per active user per day (after delta sync)
 * @param {number} [input.metadataOpsPerActiveUserPerDay=400] list, stat, journal reads and commits per active user per day
 * @param {number} [input.peakFactor=3] peak over daily average
 * @param {number} [input.qpsPerShard=20000] metadata operations one shard (primary + followers) serves at peak
 * @param {number} [input.onlineDeviceFraction=0.15] share of users with a device holding a long poll at peak
 * @param {number} [input.devicesPerUser=2] devices per online user
 * @param {number} [input.connectionsPerNotifyServer=200000] open long polls per notification server
 * @param {number} [input.bytesPerFileRecord=600] metadata per file (row, index, version head, ACL)
 * @param {number[]} [input.factors=[1, 10, 100]] growth factors to report
 * @returns {{assumptions: object, rows: object[]}}
 */
export function scaleEstimate({
  users = 10e6, dailyActiveFraction = 0.3, filesPerUser = 2000, gbPerUser = 8, dedupSaving = 0.25,
  hotFraction = 0.1, ecOverhead = 1.5, uploadMBPerActiveUserPerDay = 40, metadataOpsPerActiveUserPerDay = 400,
  peakFactor = 3, qpsPerShard = 20_000, onlineDeviceFraction = 0.15, devicesPerUser = 2,
  connectionsPerNotifyServer = 200_000, bytesPerFileRecord = 600, factors = [1, 10, 100],
} = {}) {
  const assumptions = {
    users, dailyActiveFraction, filesPerUser, gbPerUser, dedupSaving, hotFraction, ecOverhead,
    uploadMBPerActiveUserPerDay, metadataOpsPerActiveUserPerDay, peakFactor, qpsPerShard,
    onlineDeviceFraction, devicesPerUser, connectionsPerNotifyServer, bytesPerFileRecord,
  };
  const rows = factors.map((factor) => {
    const u = users * factor;
    const active = u * dailyActiveFraction;
    const logicalPB = (u * gbPerUser * 1e9) / 1e15;
    const storedPB = logicalPB * (1 - dedupSaving);
    const rawReplicatedPB = storedPB * 3;
    const rawMixedPB = storedPB * (hotFraction * 3 + (1 - hotFraction) * ecOverhead);
    const uploadPBPerDay = (active * uploadMBPerActiveUserPerDay * 1e6) / 1e15;
    const metadataQps = (active * metadataOpsPerActiveUserPerDay) / SECONDS_PER_DAY;
    const peakQps = metadataQps * peakFactor;
    const connections = u * onlineDeviceFraction * devicesPerUser;
    return {
      factor: `${factor}x`,
      users: u,
      files: u * filesPerUser,
      logicalPB: Math.round(logicalPB),
      storedPBAfterDedup: Math.round(storedPB),
      rawPBAllReplicated: Math.round(rawReplicatedPB),
      rawPBReplicatedPlusEC: Math.round(rawMixedPB),
      savedPBByEC: Math.round(rawReplicatedPB - rawMixedPB),
      uploadPBPerDay: Math.round(uploadPBPerDay * 10) / 10,
      ingressGbps: Math.round((uploadPBPerDay * 1e15 * 8) / SECONDS_PER_DAY / 1e9),
      metadataQps: Math.round(metadataQps),
      peakMetadataQps: Math.round(peakQps),
      metadataShards: Math.ceil(peakQps / qpsPerShard),
      metadataTB: Math.round((u * filesPerUser * bytesPerFileRecord) / 1e12),
      openLongPolls: connections,
      notifyServers: Math.ceil(connections / connectionsPerNotifyServer),
    };
  });
  return { assumptions, rows };
}
