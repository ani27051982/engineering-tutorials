// Connecting a Node.js application to MongoDB with the official driver: one client, safe filters,
// classes, transactions and the built-in pool.
//
// What this lesson teaches
//   1. the connection string from an environment variable; one MongoClient, close() in a finally;
//   2. building filters from user input safely (MongoDB's injection is OPERATOR injection: an
//      object such as {"$ne": null} where you expected a string);
//   3. documents into a class, with money stored as Decimal128 instead of a float;
//   4. a multi-document transaction with session.withTransaction (needs a replica set);
//   5. error handling: a unique index violation is a MongoServerError with code 11000;
//   6. the connection pool every MongoClient already has (maxPoolSize and friends).
//
// The data: one `books` collection in the database t_connect_nodejs, dropped and refilled each run.
//
// Gotchas worth remembering
//   - Create ONE MongoClient for the process and share it: it owns the pool and is safe to use from
//     every request. A client per request is the classic connection-storm bug.
//   - Express parses a JSON body, an extended form body and, up to version 4, `?title[$ne]=` into
//     an OBJECT. Dropped into a filter it becomes an operator. Check typeof, or wrap the value in {$eq: value}.
//   - User text inside $regex is a pattern too: escape it.
//   - Every operation inside withTransaction must pass { session }; one that does not runs outside
//     the transaction and is not rolled back.
//   - An insertMany with a duplicate throws MongoBulkWriteError, not MongoServerError.
//
// Run it (from databases/connect/nodejs, after npm ci, MongoDB running as a replica set):
//   node mongodb.js
//   MONGODB_URL="mongodb://host:27017/?replicaSet=rs0" node mongodb.js
//
// Author: Animesh Kumar Dubey

import { fileURLToPath } from 'node:url';
import { Decimal128, MongoBulkWriteError, MongoClient, MongoServerError } from 'mongodb';
import { BOOKS, Book, CLEAN_CODE, REFACTORING, describe, maskPassword, printer } from './books.js';

export const DB_NAME = 't_connect_nodejs';
export const DEFAULT_URL = 'mongodb://localhost:27017/?replicaSet=rs0&directConnection=true';
export const DUPLICATE_KEY = 11000;
/** What an attacker sends as the "title" field of a JSON request body. */
export const INJECTION = { $ne: null };

// ---------------------------------------------------------------------------
// 1. Settings and the client
// ---------------------------------------------------------------------------

export const url = (env = process.env) => env.MONGODB_URL ?? DEFAULT_URL;

/** One client for the whole program. Options here also size its pool (section 6). */
export async function connect(options = {}) {
  const client = new MongoClient(url(), { appName: 't_connect_nodejs', serverSelectionTimeoutMS: 5000, ...options });
  return client.connect(); // optional (the first operation connects), but fails fast on a bad URL
}

/** Drop the lesson's database and create `books` with a unique index on isbn. */
export async function reset(client) {
  await client.db(DB_NAME).dropDatabase();
  const books = client.db(DB_NAME).collection('books');
  await books.createIndex({ isbn: 1 }, { unique: true, name: 'books_isbn_key' });
  return books;
}

// ---------------------------------------------------------------------------
// 2. Safe filters and 3. documents into a class
// ---------------------------------------------------------------------------

/** Class to BSON-ready document: a JavaScript number cannot hold 39.99 exactly, Decimal128 can. */
export const toDocument = (b) => ({ isbn: b.isbn, title: b.title, author: b.author, year: b.year, price: Decimal128.fromString(b.price) });

/** Document to class (the projections leave _id out). */
export const fromDocument = (d) => new Book({ ...d, price: d.price.toString() });

export async function addBook(books, b, session = undefined) {
  await books.insertOne(toDocument(b), { session });
}

export async function addBooks(books, items) {
  return (await books.insertMany(items.map(toDocument))).insertedCount;
}

/** DO NOT DO THIS with untrusted input: an object value turns into query operators. */
export async function findByTitleUnsafe(books, title) {
  return books.countDocuments({ title });
}

/** Safe: reject anything that is not a string, and use $eq so the value can only be compared. */
export async function findByTitle(books, title) {
  if (typeof title !== 'string') throw new TypeError(`title must be a string, got ${typeof title}`);
  const docs = await books.find({ title: { $eq: title } }, { projection: { _id: 0 } }).sort({ isbn: 1 }).toArray();
  return docs.map(fromDocument);
}

/** Escape regex metacharacters: user text in $regex is code too ('.*' would match everything). */
export const escapeRegex = (text) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

export async function booksByAuthor(books, authorPrefix) {
  const docs = await books.find({ author: { $regex: `^${escapeRegex(authorPrefix)}` } }, { projection: { _id: 0 } })
    .sort({ year: 1, isbn: 1 }).toArray();
  return docs.map(fromDocument);
}

// ---------------------------------------------------------------------------
// 4. Transactions and 5. error handling
// ---------------------------------------------------------------------------

/** All or nothing across documents; withTransaction commits, or aborts and rethrows. */
export async function addBooksAtomically(client, books, items) {
  const session = client.startSession();
  try {
    await session.withTransaction(async () => {
      for (const b of items) await addBook(books, b, session);
    });
  } finally {
    await session.endSession();
  }
}

/** Code 11000, for a single write or for any write of a bulk operation. */
export function isUniqueViolation(err) {
  if (err instanceof MongoBulkWriteError) return [].concat(err.writeErrors).some((e) => e.code === DUPLICATE_KEY);
  return err instanceof MongoServerError && err.code === DUPLICATE_KEY;
}

// ---------------------------------------------------------------------------
// 6. The connection pool
// ---------------------------------------------------------------------------

/** Every MongoClient has one pool per server. These options size it. */
export function pooledClient(maxPoolSize = 2) {
  return connect({
    maxPoolSize,               // at most this many connections per server (default 100)
    minPoolSize: 0,            // connections kept open even when idle
    maxIdleTimeMS: 60_000,     // close connections idle longer than this
    waitQueueTimeoutMS: 2_000, // how long an operation waits for a free connection
  });
}

/** Many concurrent operations, one client: they queue for the pooled connections. */
export async function concurrentReads(client, count) {
  const books = client.db(DB_NAME).collection('books');
  const results = await Promise.all(Array.from({ length: count }, () => books.countDocuments({})));
  return results.length;
}

// ---------------------------------------------------------------------------
// The walkthrough
// ---------------------------------------------------------------------------

export async function demo(out) {
  const p = printer(out);
  p('== 1. connect and close');
  let client = await connect();
  try {
    p(`  ping: ${(await client.db('admin').command({ ping: 1 })).ok}`);
    const info = await client.db('admin').command({ buildInfo: 1 });
    p(`  server major version: ${info.version.split('.')[0]}`);
    p(`  replica set: ${(await client.db('admin').command({ hello: 1 })).setName} (transactions need one)`);
    const books = await reset(client);

    p('== 2. filters from user input');
    await addBook(books, BOOKS[0]);
    p(`  insertMany inserted ${await addBooks(books, BOOKS.slice(1))} more`);
    p(`  title with a quote, as a value: ${(await findByTitle(books, BOOKS[2].title)).length} document`);
    p(`  untrusted object as the filter value: { title: ${JSON.stringify(INJECTION)} }`);
    p(`    -> ${await findByTitleUnsafe(books, INJECTION)} documents: every book leaked (operator injection)`);
    try {
      await findByTitle(books, INJECTION);
    } catch (err) {
      p(`  checked and wrapped in $eq: rejected (${err.message})`);
    }
    p(`  regex from user text is escaped: ${(await booksByAuthor(books, '.*')).length} matches for '.*'`);

    p('== 3. documents into a class');
    for (const b of await booksByAuthor(books, '')) p(`  ${describe(b)}`);
    p(`  ${(await booksByAuthor(books, 'Martin'))[0]}`);
    const stored = (await books.findOne({ isbn: BOOKS[1].isbn }, { projection: { _id: 0, price: 1 } })).price;
    p(`  price is stored as ${stored._bsontype}: ${stored}`);

    p('== 4. transactions');
    try {
      await addBooksAtomically(client, books, [REFACTORING, BOOKS[1]]); // duplicate isbn: all must go
    } catch (err) {
      if (!isUniqueViolation(err)) throw err;
      p(`  batch with a duplicate aborted: still ${await books.countDocuments({})} books`);
    }
    await addBooksAtomically(client, books, [REFACTORING, CLEAN_CODE]);
    p(`  clean batch committed: now ${await books.countDocuments({})} books`);

    p('== 5. error handling');
    try {
      await addBook(books, BOOKS[0]);
    } catch (err) {
      p(`  ${err.constructor.name}: code ${err.code}, index ${JSON.stringify(err.keyPattern)}`);
      p(`  isUniqueViolation: ${isUniqueViolation(err)}`);
    }
    try {
      await books.insertMany([toDocument(BOOKS[2]), toDocument(BOOKS[3])], { ordered: false });
    } catch (err) {
      const codes = [].concat(err.writeErrors).map((e) => e.code).sort();
      p(`  insertMany({ordered: false}): ${err.constructor.name}, codes [${codes.join(', ')}], isUniqueViolation: ${isUniqueViolation(err)}`);
    }
  } finally {
    await client.close(); // closes the pool; without it the process keeps running
  }

  p('== 6. connection pool');
  client = await pooledClient(2);
  try {
    p(`  maxPoolSize: ${client.options.maxPoolSize}`);
    p(`  20 concurrent reads, one client: ${await concurrentReads(client, 20)} answered`);
  } finally {
    await client.close();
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
