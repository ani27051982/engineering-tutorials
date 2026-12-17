/**
 * Unit tests for sync.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { counterIds, randomBytes } from '../../src/errors.js';
import { FileService } from '../../src/files.js';
import { LocalTransport, SyncClient } from '../../src/sync.js';

function setup() {
  const files = new FileService({ clock: new ManualClock(Date.UTC(2026, 2, 2)), ids: counterIds('f') });
  const device = (user) => new SyncClient({ transport: new LocalTransport(files, user) });
  return { files, device };
}

describe('SyncClient', () => {
  it('uploads every block of a new file once, even repeated ones', async () => {
    const { files, device } = setup();
    const block = randomBytes(20_000, 1);
    // The same 20 KB twice: with CDC the second copy reuses most blocks.
    const data = Buffer.concat([block, block]);
    const { file, stats } = await device('ana').upload('twice.bin', data);
    assert.equal(stats.fileBytes, 40_000);
    assert.ok(stats.uploadedBytes < 40_000, `${stats.uploadedBytes}`);
    assert.equal(files.blocks.stats().storedBytes, stats.uploadedBytes);
    assert.ok(files.read('ana', file.id).equals(data));
  });

  it('uploads only changed blocks on save', async () => {
    const { device } = setup();
    const laptop = device('ana');
    const data = randomBytes(200_000, 2);
    const { file } = await laptop.upload('a.bin', data);
    const edited = Buffer.from(data);
    edited.write('EDIT', 120_000);
    const r = await laptop.save(file.id, edited);
    assert.equal(r.status, 'saved');
    assert.equal(r.stats.uploadedBlocks, 1);
    assert.ok(r.stats.uploadedBytes < 70_000);
    assert.equal(laptop.baseVersion(file.id), 2);
  });

  it('pulls only blocks the device does not hold', async () => {
    const { device } = setup();
    const laptop = device('ana');
    const phone = device('ana');
    const data = randomBytes(100_000, 3);
    const { file } = await laptop.upload('a.bin', data);
    const first = await phone.pull(file.id);
    assert.equal(first.stats.downloadedBytes, 100_000);
    const edited = Buffer.concat([data, Buffer.from('tail')]);
    await laptop.save(file.id, edited);
    const second = await phone.pull(file.id);
    assert.ok(second.data.equals(edited));
    assert.equal(second.stats.downloadedBlocks, 1);
    assert.equal(second.version, 2);
  });

  it('does not move its base on a conflict, and saves cleanly after a pull', async () => {
    const { files, device } = setup();
    const ana = device('ana');
    const bob = device('bob');
    const { file } = await ana.upload('doc.txt', Buffer.from('base text '.repeat(500)));
    files.share('ana', file.id, 'bob', 'editor');
    await bob.pull(file.id);
    await bob.save(file.id, Buffer.from('bob text '.repeat(500)));
    const r = await ana.save(file.id, Buffer.from('ana text '.repeat(500)));
    assert.equal(r.status, 'conflict');
    assert.equal(ana.baseVersion(file.id), 1);
    assert.equal(ana.baseVersion(r.conflictedCopy.id), 1);
    await ana.pull(file.id);
    assert.equal((await ana.save(file.id, Buffer.from('merged '.repeat(500)))).status, 'saved');
  });

  it('refuses to save a file it never synced', async () => {
    const { device } = setup();
    await assert.rejects(device('ana').save('f9', Buffer.from('x')), /not synced/);
  });

  it('rejects a block that fails verification on download', async () => {
    const { files } = setup();
    const ana = new SyncClient({ transport: new LocalTransport(files, 'ana') });
    const { file } = await ana.upload('a', Buffer.from('content'));
    const transport = new LocalTransport(files, 'ana');
    transport.readBlock = async () => Buffer.from('tampered');
    await assert.rejects(new SyncClient({ transport }).pull(file.id), /failed verification/);
  });
});
