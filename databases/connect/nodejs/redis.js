// Connecting a Node.js application to Redis with node-redis: createClient, safe arguments, classes,
// MULTI/EXEC, WATCH and createClientPool.
//
// What this lesson teaches
//   1. the URL from an environment variable; createClient().connect(), and close() in a finally;
//   2. why Redis commands need no escaping (arguments are length-prefixed), and where injection
//      still exists: Lua script text. Pass input through keys and arguments instead;
//   3. hashes into a class: every field comes back as a string, so convert types yourself;
//   4. transactions: MULTI/EXEC (no rollback!) and WATCH for optimistic check-and-set;
//   5. "unique violation": Redis has no constraints. Enforce uniqueness with an atomic script, and
//      recognise server errors (ErrorReply, e.g. WRONGTYPE);
//   6. pools: one client already pipelines every concurrent command over ONE connection, so most
//      apps need no pool. createClientPool is for commands that hold a connection (WATCH, BLPOP).
//
// The data: book hashes under the key prefix t_connect_nodejs:, plus a sorted set indexing them by
// year. Only keys with that prefix are deleted (SCAN, never FLUSHALL: the server is shared).
//
// Gotchas worth remembering
//   - Attach client.on('error', ...) : node-redis emits 'error' on every reconnect attempt, and an
//     EventEmitter 'error' with no listener crashes the process. duplicate() copies the options but
//     not the listeners: attach one to every copy.
//   - WATCH belongs to a connection. On a shared client, any other command between WATCH and EXEC
//     runs on that same connection; use a dedicated client (duplicate()) or pool.execute().
//   - multi().exec() runs the queued commands even if one fails; node-redis then rejects with a
//     MultiErrorReply whose .replies show which ones succeeded. Nothing is rolled back.
//
// Run it (from databases/connect/nodejs, after npm ci, Redis running):
//   node redis.js
//   REDIS_URL=redis://:secret@host:6379/0 node redis.js
//
// Author: Animesh Kumar Dubey

import { fileURLToPath } from 'node:url';
import { createClient, createClientPool, ErrorReply, WatchError } from 'redis';
import { BOOKS, Book, CLEAN_CODE, REFACTORING, describe, maskPassword, printer } from './books.js';

export const PREFIX = 't_connect_nodejs:';
export const DEFAULT_URL = 'redis://localhost:6379/0';
/** Text that would break a hand-built protocol line or a script: quotes, CRLF and a fake command. */
export const NASTY = "x' OR '1'='1\r\n*1\r\n$8\r\nFLUSHALL\r\n";

// Atomic "insert if absent": the check and the writes run as one step on the server. Input arrives
// ONLY through KEYS and ARGV, so the script text never changes and the server caches it once.
export const ADD_UNIQUE = `
if redis.call('EXISTS', KEYS[1]) == 1 then
  return 0
end
redis.call('HSET', KEYS[1], 'isbn', ARGV[1], 'title', ARGV[2], 'author', ARGV[3], 'year', ARGV[4], 'price', ARGV[5])
redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
return 1
`;

export class DuplicateBook extends Error {
  constructor(isbn) {
    super(isbn);
    this.name = 'DuplicateBook';
  }
}

// ---------------------------------------------------------------------------
// 1. Settings and the client
// ---------------------------------------------------------------------------

export const url = (env = process.env) => env.REDIS_URL ?? DEFAULT_URL;

const logError = (err) => console.error(`redis: ${err.code ?? err.message}`);

/** One connected client for the whole program. */
export async function connect() {
  const client = createClient({ url: url(), name: 't_connect_nodejs', socket: { connectTimeout: 5000 } });
  client.on('error', logError); // node-redis retries for ever: without a log line it just hangs
  return client.connect();
}

/** A second connection with the same settings. duplicate() does not copy the event listeners, and
 *  without one for 'error' a dropped connection would crash the process. */
async function connectDuplicate(client) {
  const own = client.duplicate();
  own.on('error', logError);
  return own.connect();
}

/** Every key of this lesson starts with PREFIX: one namespace, easy to find and delete. */
export const key = (...parts) => PREFIX + parts.join(':');

/** Delete only this lesson's keys. SCAN walks the keyspace in steps; KEYS would block the server. */
export async function reset(client) {
  let deleted = 0;
  for await (const keys of client.scanIterator({ MATCH: `${PREFIX}*`, COUNT: 500 })) {
    if (keys.length) deleted += await client.del(keys);
  }
  return deleted;
}

// ---------------------------------------------------------------------------
// 2. Arguments, not text, and 3. hashes into a class
// ---------------------------------------------------------------------------

export const toHash = (b) => ({ isbn: b.isbn, title: b.title, author: b.author, year: String(b.year), price: b.price });

/** Every field comes back as a string: the types live in your code, not in Redis. */
export const fromHash = (h) => new Book({ ...h, year: Number(h.year) });

/** Hash plus index entry, atomically. Throws DuplicateBook when the isbn exists. */
export async function addBook(client, b) {
  const h = toHash(b);
  const added = await client.eval(ADD_UNIQUE, {
    keys: [key('book', b.isbn), key('books', 'by_year')],
    arguments: [h.isbn, h.title, h.author, h.year, h.price],
  });
  if (added === 0) throw new DuplicateBook(b.isbn);
}

/** DO NOT DO THIS: user text pasted into Lua becomes code (and a new cached script each time). */
export const unsafeScript = (title) => `return redis.call('HSET', KEYS[1], 'note', '${title}')`;

/** Any bytes survive as an argument: RESP sends each argument's length first. */
export async function roundTrip(client, value) {
  await client.set(key('note'), value);
  return (await client.get(key('note'))) === value;
}

export async function getBook(client, isbn) {
  const h = await client.hGetAll(key('book', isbn));
  return Object.keys(h).length ? fromHash(h) : null; // a missing key is an empty object, not an error
}

/** Read the index, then fetch every hash in ONE round trip (a pipeline, no MULTI). */
export async function booksByYear(client) {
  const isbns = await client.zRange(key('books', 'by_year'), 0, -1); // score order, ties by member
  const pipeline = client.multi();
  for (const isbn of isbns) pipeline.hGetAll(key('book', isbn));
  return (await pipeline.execAsPipeline()).map(fromHash);
}

export const countBooks = (client) => client.zCard(key('books', 'by_year'));

// ---------------------------------------------------------------------------
// 4. Transactions
// ---------------------------------------------------------------------------

/** MULTI/EXEC: queued, then run back to back; no other client's command runs in between. */
export async function addBooksMulti(client, books) {
  const tx = client.multi();
  for (const b of books) tx.hSet(key('book', b.isbn), toHash(b)).zAdd(key('books', 'by_year'), { score: b.year, value: b.isbn });
  return tx.exec();
}

/** One command fails at EXEC time; the one before it has already been applied. */
export async function noRollback(client) {
  const k = key('book', BOOKS[0].isbn);
  let error = 'no error';
  try {
    await client.multi().hSet(k, 'price', '44.00').hIncrBy(k, 'title', 1).exec();
  } catch (err) {
    error = `${err.constructor.name}: ${err.replies[err.errorIndexes[0]].message.replace(/^ERR /, '')}`;
  }
  return [error, await client.hGet(k, 'price')];
}

/** Optimistic locking on a dedicated connection: WATCH, read, MULTI/EXEC, retry on WatchError. */
export async function raisePrice(client, isbn, by) {
  const k = key('book', isbn);
  const own = await connectDuplicate(client); // WATCH state must not be shared
  try {
    for (;;) {
      await own.watch(k);
      const current = Number(await own.hGet(k, 'price'));
      try {
        await own.multi().hSet(k, 'price', (current + by).toFixed(2)).exec();
        return own.hGet(k, 'price');
      } catch (err) {
        if (!(err instanceof WatchError)) throw err; // someone else wrote first: read again
      }
    }
  } finally {
    await own.close();
  }
}

/** A second client changes the watched key before EXEC: the transaction is not applied. */
export async function watchConflict(client, isbn) {
  const k = key('book', isbn);
  const own = await connectDuplicate(client);
  try {
    await own.watch(k);
    await own.hGet(k, 'price');
    await client.hSet(k, 'price', '1.00'); // someone else writes in between
    try {
      await own.multi().hSet(k, 'price', '99.00').exec();
      return 'applied';
    } catch (err) {
      if (!(err instanceof WatchError)) throw err;
      return `WatchError, price stays ${await client.hGet(k, 'price')}`;
    }
  } finally {
    await own.close();
  }
}

// ---------------------------------------------------------------------------
// 6. Pools
// ---------------------------------------------------------------------------

/** A pool of 1 to `maximum` connections; a command waits acquireTimeout ms for a free one. */
export async function makePool(maximum = 2, acquireTimeout = 200) {
  const pool = createClientPool({ url: url() }, { minimum: 1, maximum, acquireTimeout });
  pool.on('error', logError);
  return pool.connect();
}

/** pool.execute lends one connection for the whole callback: hold all of them, then ask again. */
export async function exhaustPool(pool, maximum) {
  let release;
  const gate = new Promise((resolve) => { release = resolve; });
  const started = [];
  const holders = Array.from({ length: maximum }, () => pool.execute(async (c) => {
    started.push(await c.ping());
    await gate;
  }));
  while (started.length < maximum) await new Promise((r) => setTimeout(r, 5));
  try {
    await pool.ping();
    return 'got a connection (unexpected)';
  } catch (err) {
    return `${err.constructor.name}: ${err.message}`;
  } finally {
    release();
    await Promise.all(holders);
  }
}

// ---------------------------------------------------------------------------
// The walkthrough
// ---------------------------------------------------------------------------

export async function demo(out) {
  const p = printer(out);
  p('== 1. connect and close');
  const client = await connect();
  try {
    p(`  ping: ${await client.ping()}`);
    const version = (await client.info('server')).match(/redis_version:(\d+)/)[1];
    p(`  server major version: ${version}`);
    await reset(client);

    p('== 2. arguments, not text');
    for (const b of BOOKS) await addBook(client, b);
    p(`  added ${await countBooks(client)} books with one Lua script (keys and arguments)`);
    p(`  quotes, CRLF and a fake FLUSHALL survive as a plain value: ${await roundTrip(client, NASTY)}`);
    p(`  Lua built from text: ${unsafeScript(BOOKS[2].title)}`);
    try {
      await client.eval(unsafeScript(BOOKS[2].title), { keys: [key('note:lua')], arguments: [] });
    } catch (err) {
      p(`    -> the quote in Hacker's breaks the script: ${err.message.split(':')[0]}`);
    }

    p('== 3. hashes into a class');
    for (const b of await booksByYear(client)) p(`  ${describe(b)}`);
    p(`  ${await getBook(client, BOOKS[1].isbn)}`);
    const raw = await client.hGetAll(key('book', BOOKS[1].isbn));
    p(`  raw field types: ${[...new Set(Object.values(raw).map((v) => typeof v))].join(', ')}`);
    p(`  missing key: ${await getBook(client, 'nope')}`);

    p('== 4. transactions');
    const replies = await addBooksMulti(client, [REFACTORING, CLEAN_CODE]);
    p(`  MULTI/EXEC replies [${replies.join(', ')}]: now ${await countBooks(client)} books`);
    const [error, price] = await noRollback(client);
    p(`  EXEC with a failing command: ${error}; the HSET before it stayed: price ${price}`);
    p(`  WATCH + MULTI raised a price to ${await raisePrice(client, BOOKS[3].isbn, 5)}`);
    p(`  concurrent write between WATCH and EXEC: ${await watchConflict(client, BOOKS[2].isbn)}`);

    p('== 5. error handling');
    try {
      await addBook(client, BOOKS[0]);
    } catch (err) {
      p(`  duplicate isbn ${err.message} refused by the script: ${err.name}`);
    }
    try {
      await client.lPush(key('book', BOOKS[0].isbn), 'oops'); // a list command on a hash
    } catch (err) {
      p(`  ${err instanceof ErrorReply ? 'ErrorReply' : err.constructor.name}: ${err.message.split(' ')[0]}`);
    }

    p('== 6. pools');
    const answers = await Promise.all(Array.from({ length: 10 }, () => client.ping()));
    p(`  10 concurrent commands on ONE client (auto-pipelined): ${answers.length} answered`);
  } finally {
    await client.close(); // waits for pending replies, then closes the socket
  }
  const pool = await makePool(2);
  try {
    p(`  createClientPool, both connections busy: ${await exhaustPool(pool, 2)}`);
    p(`  after they are released: ${await pool.ping()}`);
  } finally {
    await pool.close();
  }
}

export async function main() {
  console.log(`connecting to ${maskPassword(url())}`);
  await demo(process.stdout);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main().catch((err) => {
    console.error(err);
    process.exitCode = 1;
  });
}
