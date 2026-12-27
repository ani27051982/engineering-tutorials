// Integration tests for the MongoDB and Redis lessons (mongodb.js, redis.js) against real servers.
//
// Author: Animesh Kumar Dubey

import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, test } from 'node:test';
import { BOOKS, REFACTORING } from '../../books.js';
import * as mongodb from '../../mongodb.js';
import * as redis from '../../redis.js';
import { skipUnless } from '../helpers.js';

describe('mongodb', { skip: skipUnless('mongodb') }, () => {
  let client;
  let books;
  before(async () => { client = await mongodb.connect(); });
  after(async () => {
    await client.db(mongodb.DB_NAME).dropDatabase();
    await client.close();
  });
  beforeEach(async () => { books = await mongodb.reset(client); });

  test('operator injection leaks; the safe filter does not', async () => {
    await mongodb.addBooks(books, BOOKS);
    assert.equal(await mongodb.findByTitleUnsafe(books, mongodb.INJECTION), 4);
    await assert.rejects(mongodb.findByTitle(books, mongodb.INJECTION), TypeError);
    assert.deepEqual((await mongodb.findByTitle(books, "Hacker's Delight")).map((b) => b.isbn), ['9780321842688']);
    assert.deepEqual(await mongodb.booksByAuthor(books, '.*'), []);
  });

  test('documents come back as Book objects', async () => {
    await mongodb.addBooks(books, BOOKS);
    const found = await mongodb.booksByAuthor(books, '');
    assert.deepEqual(found.map((b) => b.year), [2012, 2017, 2018, 2022]);
    assert.deepEqual(found[1], BOOKS[1]);
  });

  test('a transaction aborts the whole batch on a duplicate', async () => {
    await mongodb.addBooks(books, BOOKS);
    await assert.rejects(mongodb.addBooksAtomically(client, books, [REFACTORING, BOOKS[0]]), (err) => mongodb.isUniqueViolation(err));
    assert.equal(await books.countDocuments({}), 4);
    await mongodb.addBooksAtomically(client, books, [REFACTORING]);
    assert.equal(await books.countDocuments({}), 5);
  });

  test('insertMany reports duplicates as a bulk write error', async () => {
    await mongodb.addBooks(books, BOOKS);
    await assert.rejects(books.insertMany(BOOKS.slice(0, 2).map(mongodb.toDocument), { ordered: false }),
      (err) => err.constructor.name === 'MongoBulkWriteError' && mongodb.isUniqueViolation(err));
  });

  test('pool options and one shared client', async () => {
    await mongodb.addBooks(books, BOOKS);
    const pooled = await mongodb.pooledClient(2);
    try {
      assert.equal(pooled.options.maxPoolSize, 2);
      assert.equal(await mongodb.concurrentReads(pooled, 10), 10);
    } finally {
      await pooled.close();
    }
  });
});

describe('redis', { skip: skipUnless('redis') }, () => {
  let client;
  before(async () => { client = await redis.connect(); });
  after(async () => {
    await redis.reset(client);
    await client.close();
  });
  beforeEach(async () => { await redis.reset(client); });

  test('reset deletes only keys with the prefix', async () => {
    const guard = 't_connect_nodejs_guard'; // same letters but no ':' so not in the namespace
    await client.set(guard, 'keep');
    try {
      await redis.addBook(client, BOOKS[0]);
      assert.equal(await redis.reset(client), 2); // the hash and the index
      assert.equal(await client.get(guard), 'keep');
    } finally {
      await client.del(guard);
    }
  });

  test('the script refuses a duplicate and keeps the index in step', async () => {
    for (const b of BOOKS) await redis.addBook(client, b);
    await assert.rejects(redis.addBook(client, BOOKS[0]), redis.DuplicateBook);
    assert.equal(await redis.countBooks(client), 4);
    assert.deepEqual((await redis.booksByYear(client)).map((b) => b.year), [2012, 2017, 2018, 2022]);
  });

  test('arguments are binary safe', async () => {
    assert.ok(await redis.roundTrip(client, redis.NASTY));
    assert.equal(await client.exists('FLUSHALL'), 0);
  });

  test('EXEC has no rollback and WATCH detects a concurrent write', async () => {
    for (const b of BOOKS) await redis.addBook(client, b);
    assert.deepEqual(await redis.noRollback(client), ['MultiErrorReply: hash value is not an integer', '44.00']);
    assert.equal(await redis.raisePrice(client, BOOKS[3].isbn, 1.01), '61.00');
    assert.equal(await redis.watchConflict(client, BOOKS[2].isbn), 'WatchError, price stays 1.00');
  });

  test('a connection lost between WATCH and EXEC is retried and does not crash the process', async () => {
    await redis.addBook(client, BOOKS[3]);
    const losesItsConnection = {
      duplicate() {
        const own = client.duplicate();
        const hGet = own.hGet.bind(own);
        own.hGet = async (...args) => {
          own.hGet = hGet; // only the first read
          const value = await hGet(...args);
          const back = new Promise((resolve) => { own.once('ready', resolve); });
          await client.sendCommand(['CLIENT', 'KILL', 'ID', String(await own.clientId())]);
          await back;
          return value;
        };
        return own;
      },
    };
    assert.equal(await redis.raisePrice(losesItsConnection, BOOKS[3].isbn, 1), '60.99');
  });

  test('a full pool times out and recovers', async () => {
    const pool = await redis.makePool(2, 100);
    try {
      assert.match(await redis.exhaustPool(pool, 2), /^TimeoutError/);
      assert.equal(await pool.ping(), 'PONG');
    } finally {
      await pool.close();
    }
  });
});
