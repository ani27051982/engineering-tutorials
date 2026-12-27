// Connecting a Node.js application to PostgreSQL with node-postgres (pg): Client, Pool, $1 parameters.
//
// What this lesson teaches
//   1. connection settings from environment variables; connect, and ALWAYS end() in a finally;
//   2. parameterised queries ($1, $2, ...) and WHY string concatenation is a bug;
//   3. rows into a class (Book.fromRow), and why NUMERIC and bigint arrive as strings;
//   4. a transaction: BEGIN / COMMIT / ROLLBACK on ONE client;
//   5. error handling: a unique violation has err.code === '23505' (and err.constraint);
//   6. pg.Pool: reuse, and what happens when every connection is busy.
//
// The data: one `books` table in the schema t_connect_nodejs (dropped and recreated each run).
//
// Gotchas worth remembering
//   - pg sends the SQL text and the values separately (the extended query protocol): the server
//     never parses a value as SQL. Never build SQL with template strings from input.
//   - pool.query() may run each call on a DIFFERENT connection. A transaction needs
//     `const client = await pool.connect()` and client.release() in a finally.
//   - count(*) is bigint and NUMERIC is arbitrary precision: pg returns both as strings because a
//     JavaScript number would lose digits. Cast (::int) or convert deliberately.
//   - After an error inside a transaction PostgreSQL rejects every statement (25P02) until ROLLBACK.
//   - An idle client in a Pool can be dropped by the server or a proxy; pg emits 'error' on the
//     pool. Always attach pool.on('error', ...) in a long-running app, or the process crashes.
//
// Run it (from databases/connect/nodejs, after npm ci, PostgreSQL running):
//   node postgresql.js
//   PG_HOST=db.example.com PG_PASSWORD=secret node postgresql.js
//
// Author: Animesh Kumar Dubey

import { fileURLToPath } from 'node:url';
import pg from 'pg';
import { BOOKS, Book, CLEAN_CODE, INJECTION, REFACTORING, describe, printer } from './books.js';

const { Client, Pool } = pg;
export const SCHEMA = 't_connect_nodejs';
export const TABLE = `${SCHEMA}.books`;
const COLUMNS = 'id, isbn, title, author, year, price';

// ---------------------------------------------------------------------------
// 1. Settings and connections
// ---------------------------------------------------------------------------

/** Connection settings from the environment, with the docker-compose values as defaults. */
export function settings(env = process.env) {
  return {
    host: env.PG_HOST ?? 'localhost',
    port: Number(env.PG_PORT ?? 5432),
    user: env.PG_USER ?? 'tutorial',
    password: env.PG_PASSWORD ?? 'tutorial',
    database: env.PG_DATABASE ?? 'tutorial',
    application_name: 't_connect_nodejs',
  };
}

export const safeUrl = (s) => `postgresql://${s.user}:***@${s.host}:${s.port}/${s.database}`;

/** One connected client. The caller must `await client.end()` (use try/finally). */
export async function connect() {
  const client = new Client(settings());
  await client.connect();
  return client;
}

/** Create the lesson's schema and an empty books table (drops only our own table). */
export async function reset(client) {
  await client.query('BEGIN'); // DDL is transactional in PostgreSQL: all of it or none
  try {
    await client.query(`CREATE SCHEMA IF NOT EXISTS ${SCHEMA}`);
    await client.query(`DROP TABLE IF EXISTS ${TABLE}`);
    await client.query(`CREATE TABLE ${TABLE} (
        id     integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
        isbn   varchar(13)  NOT NULL CONSTRAINT books_isbn_key UNIQUE,
        title  varchar(200) NOT NULL,
        author varchar(100) NOT NULL,
        year   integer      NOT NULL,
        price  numeric(6,2) NOT NULL)`);
    await client.query('COMMIT');
  } catch (err) {
    await client.query('ROLLBACK');
    throw err;
  }
}

// ---------------------------------------------------------------------------
// 2. Parameterised queries and 3. rows into a class
// ---------------------------------------------------------------------------

/** Insert one book; RETURNING gives the generated id in the same round trip. */
export async function addBook(client, b) {
  const { rows } = await client.query(
    `INSERT INTO ${TABLE} (isbn, title, author, year, price) VALUES ($1, $2, $3, $4, $5) RETURNING id`,
    [b.isbn, b.title, b.author, b.year, b.price],
  );
  return rows[0].id;
}

/** Many rows in ONE statement: five array parameters, unnest() turns them back into rows. */
export async function addBooks(client, books) {
  const col = (k) => books.map((b) => b[k]);
  const { rowCount } = await client.query(
    `INSERT INTO ${TABLE} (isbn, title, author, year, price)
     SELECT * FROM unnest($1::varchar[], $2::varchar[], $3::varchar[], $4::int[], $5::numeric[])`,
    [col('isbn'), col('title'), col('author'), col('year'), col('price')],
  );
  return rowCount;
}

/** The right way: the title travels as a value, so quotes in it are just characters. */
export async function findByTitle(client, title) {
  const { rows } = await client.query(`SELECT ${COLUMNS} FROM ${TABLE} WHERE title = $1 ORDER BY id`, [title]);
  return rows.map(Book.fromRow);
}

/** DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself. */
export const unsafeSql = (title) => `SELECT id FROM ${TABLE} WHERE title = '${title}'`;

/** Runs the concatenated query to show the damage: returns how many rows it leaked. */
export async function findByTitleUnsafe(client, title) {
  return (await client.query(unsafeSql(title))).rowCount;
}

export async function booksByAuthor(client, authorLike) {
  const { rows } = await client.query(
    `SELECT ${COLUMNS} FROM ${TABLE} WHERE author LIKE $1 ORDER BY year, id`, [authorLike]);
  return rows.map(Book.fromRow);
}

/** count(*) is bigint: pg returns it as the string '4'. Cast to int when it surely fits. */
export async function countBooks(client) {
  const { rows } = await client.query(`SELECT count(*)::int AS n FROM ${TABLE}`);
  return rows[0].n;
}

// ---------------------------------------------------------------------------
// 4. Transactions and 5. error handling
// ---------------------------------------------------------------------------

/** All or nothing, on one client. */
export async function addBooksAtomically(client, books) {
  await client.query('BEGIN');
  try {
    for (const b of books) await addBook(client, b);
    await client.query('COMMIT');
  } catch (err) {
    await client.query('ROLLBACK').catch(() => {}); // a lost connection cannot roll back either: report err
    throw err;
  }
}

/** Match on the SQLSTATE, not on the message text (messages are translated). */
export const isUniqueViolation = (err) => err?.code === '23505';

/** After an error PostgreSQL ignores the rest of the transaction until ROLLBACK. */
export async function abortedTransactionGotcha(client) {
  const seen = [];
  await client.query('BEGIN');
  try {
    await addBook(client, BOOKS[0]);
  } catch (err) {
    seen.push(`insert failed: ${err.code}`);
  }
  try {
    await countBooks(client);
  } catch (err) {
    seen.push(`next SELECT failed: ${err.code} (in_failed_sql_transaction)`);
  }
  await client.query('ROLLBACK');
  seen.push(`after rollback: ${await countBooks(client)} books`);
  return seen;
}

// ---------------------------------------------------------------------------
// 6. Connection pool
// ---------------------------------------------------------------------------

/** max: connections at most; connectionTimeoutMillis: how long connect() waits for a free one. */
export function makePool(max = 2, timeoutMs = 200) {
  const pool = new Pool({ ...settings(), max, connectionTimeoutMillis: timeoutMs, idleTimeoutMillis: 10_000 });
  pool.on('error', () => {}); // an idle client died: the pool replaces it; do not crash
  return pool;
}

/** Borrow and release `borrows` times; count the distinct server processes that served them. */
export async function sessionsUsed(pool, borrows) {
  const pids = new Set();
  for (let i = 0; i < borrows; i++) {
    const client = await pool.connect();
    try {
      pids.add((await client.query('SELECT pg_backend_pid() AS pid')).rows[0].pid);
    } finally {
      client.release(); // forget this and the pool runs dry
    }
  }
  return pids.size;
}

/** Hold every connection, then ask for one more. */
export async function exhaustPool(pool, max) {
  const held = await Promise.all(Array.from({ length: max }, () => pool.connect()));
  try {
    const extra = await pool.connect();
    extra.release();
    return 'got a connection (unexpected)';
  } catch (err) {
    return err.message;
  } finally {
    held.forEach((c) => c.release());
  }
}

// ---------------------------------------------------------------------------
// The walkthrough
// ---------------------------------------------------------------------------

export async function demo(out) {
  const p = printer(out);
  p('== 1. connect and close');
  let client = await connect();
  try {
    const { rows } = await client.query('SELECT current_database() AS db, current_user AS usr, current_setting(\'server_version_num\')::int / 10000 AS major');
    p(`  connected to database ${rows[0].db} as ${rows[0].usr}`);
    p(`  server major version: ${rows[0].major}`);
    await reset(client);
  } finally {
    await client.end(); // without this the process never exits: the socket keeps it alive
  }
  p('  closed in finally: end() resolved');

  client = await connect();
  try {
    p('== 2. parameterised queries');
    p(`  first insert returned id ${await addBook(client, BOOKS[0])}`);
    p(`  unnest() inserted ${await addBooks(client, BOOKS.slice(1))} more in one statement`);
    p(`  title with a quote, as a parameter: ${(await findByTitle(client, BOOKS[2].title)).length} row`);
    p(`  string concatenation builds: ${unsafeSql(INJECTION)}`);
    p(`    -> ${await findByTitleUnsafe(client, INJECTION)} rows: every book leaked (SQL injection)`);
    p(`  parameterised, same input: ${(await findByTitle(client, INJECTION)).length} rows`);

    p('== 3. rows into a class');
    for (const b of await booksByAuthor(client, '%')) p(`  ${describe(b)}`);
    p(`  ${(await booksByAuthor(client, 'Martin%'))[0]}`);
    const raw = (await client.query(`SELECT price, count(*) OVER () AS n FROM ${TABLE} WHERE id = 2`)).rows[0];
    p(`  raw types from pg: price ${typeof raw.price} '${raw.price}', count(*) ${typeof raw.n} '${raw.n}'`);

    p('== 4. transactions');
    try {
      await addBooksAtomically(client, [REFACTORING, BOOKS[1]]); // duplicate isbn: all must go
    } catch (err) {
      if (!isUniqueViolation(err)) throw err;
      p(`  batch with a duplicate rolled back: still ${await countBooks(client)} books`);
    }
    await addBooksAtomically(client, [REFACTORING, CLEAN_CODE]);
    p(`  clean batch committed: now ${await countBooks(client)} books`);
    p('  note: the failed batch still used identity values, so ids have a gap');

    p('== 5. error handling');
    try {
      await addBook(client, BOOKS[0]);
    } catch (err) {
      p(`  ${err.constructor.name}: code ${err.code}, constraint ${err.constraint}`);
      p(`  isUniqueViolation: ${isUniqueViolation(err)}`);
    }
    for (const line of await abortedTransactionGotcha(client)) p(`  ${line}`);
  } finally {
    await client.end();
  }

  p('== 6. connection pool (pg.Pool)');
  const pool = makePool(2);
  try {
    p(`  5 borrows were served by at most 2 server sessions: ${(await sessionsUsed(pool, 5)) <= 2}`);
    p(`  borrowing a third with max=2: ${await exhaustPool(pool, 2)}`);
    const { rows } = await pool.query(`SELECT count(*)::int AS n FROM ${TABLE}`); // borrow+release in one call
    p(`  pool.query() for one-off statements: ${rows[0].n} books`);
  } finally {
    await pool.end();
  }
  p(`  pool ended: ${pool.ended}`);
}

export async function main() {
  console.log(`connecting to ${safeUrl(settings())}`);
  await demo(process.stdout);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main().catch((err) => {
    console.error(err);
    process.exitCode = 1;
  });
}
