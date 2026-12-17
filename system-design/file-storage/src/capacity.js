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
