// Connecting a Node.js application to MySQL with mysql2: prepared statements, transactions, createPool.
//
// What this lesson teaches
//   1. connection settings from environment variables; connect, and ALWAYS end() in a finally;
//   2. parameterised queries: execute() (server-side prepared statement) and query() (client-side
//      escaping), and WHY string concatenation is a bug;
//   3. rows into a class (Book.fromRow), and why DECIMAL arrives as a string;
//   4. a transaction: beginTransaction / commit / rollback;
//   5. error handling: a unique violation has err.code 'ER_DUP_ENTRY' (errno 1062, SQLSTATE 23000);
//   6. mysql2's createPool, and what happens when every connection is busy.
//
// The data: one `books` table in the database t_connect_nodejs (dropped and recreated each run).
//
// Gotchas worth remembering
//   - Import 'mysql2/promise' for async/await; plain 'mysql2' is the callback API.
//   - execute() prepares the statement on the server and caches it per connection; query() escapes
//     the values on the client and sends one string. Both are safe; your own template string is not.
//   - The first login after the server starts fails with PUBLIC_KEY_RETRIEVAL_NOT_ALLOWED unless the
//     connection uses TLS or allows fetching the server's public key. settings() allows it for this
//     computer only; for any other server set `ssl`, or someone in between can take the password.
//   - multipleStatements is false by default. Keep it that way: it stops "'; DROP TABLE ..." from
//     ever running a second statement.
//   - A failed statement rolls back only itself; the transaction stays open with the earlier rows.
//     A deadlock (ER_LOCK_DEADLOCK, 1213) rolls back the whole transaction: run it again.
//   - DDL (CREATE, DROP, ALTER) commits the open transaction implicitly.
//   - The server drops connections that send no statement for wait_timeout seconds. A pool replaces
//     them; enableKeepAlive does not prevent it (it keeps firewalls from dropping the TCP session).
//
// Run it (from databases/connect/nodejs, after npm ci, MySQL running):
//   node mysql.js
//   MYSQL_HOST=db.example.com MYSQL_PASSWORD=secret node mysql.js
//
// Author: Animesh Kumar Dubey

import { fileURLToPath } from 'node:url';
import mysql from 'mysql2/promise';
import { BOOKS, Book, CLEAN_CODE, INJECTION, REFACTORING, describe, printer } from './books.js';

export const DATABASE = 't_connect_nodejs';
const TABLE = 'books';
const COLUMNS = 'id, isbn, title, author, year, price';
const INSERT = `INSERT INTO ${TABLE} (isbn, title, author, year, price) VALUES (?, ?, ?, ?, ?)`;

// ---------------------------------------------------------------------------
// 1. Settings and connections
// ---------------------------------------------------------------------------

/** Connection settings from the environment, with the docker-compose values as defaults. */
export function settings(env = process.env) {
  const host = env.MYSQL_HOST ?? '127.0.0.1';
  return {
    host,
    port: Number(env.MYSQL_PORT ?? 3306),
    user: env.MYSQL_USER ?? 'root',
    password: env.MYSQL_PASSWORD ?? 'tutorial',
    allowPublicKeyRetrieval: ['localhost', '127.0.0.1', '::1'].includes(host),
  };
}

export const safeUrl = (s) => `mysql://${s.user}:***@${s.host}:${s.port}/${DATABASE}`;

/** One connection (utf8mb4 is mysql2's default charset). The caller must `await conn.end()`. */
export async function connect(database = DATABASE) {
  return mysql.createConnection({ ...settings(), database });
}

/** Create the lesson's database and an empty books table (drops only our own table). */
export async function reset() {
  const conn = await connect(null);
  try {
    await conn.query(`CREATE DATABASE IF NOT EXISTS ${DATABASE}`);
    await conn.query(`DROP TABLE IF EXISTS ${DATABASE}.${TABLE}`);
    await conn.query(`CREATE TABLE ${DATABASE}.${TABLE} (
        id     INT          AUTO_INCREMENT PRIMARY KEY,
        isbn   VARCHAR(13)  NOT NULL,
        title  VARCHAR(200) NOT NULL,
        author VARCHAR(100) NOT NULL,
        year   INT          NOT NULL,
        price  DECIMAL(6,2) NOT NULL,
        CONSTRAINT books_isbn_key UNIQUE (isbn))`);
  } finally {
    await conn.end();
  }
}

// ---------------------------------------------------------------------------
// 2. Parameterised queries and 3. rows into a class
// ---------------------------------------------------------------------------

/** execute(): a server-side prepared statement. The result header carries insertId. */
export async function addBook(conn, b) {
  const [result] = await conn.execute(INSERT, [b.isbn, b.title, b.author, b.year, b.price]);
  return result.insertId;
}

/** query() with `VALUES ?` and an array of arrays expands into ONE multi-row INSERT. */
export async function addBooks(conn, books) {
  const [result] = await conn.query(`INSERT INTO ${TABLE} (isbn, title, author, year, price) VALUES ?`,
    [books.map((b) => [b.isbn, b.title, b.author, b.year, b.price])]);
  return result.affectedRows;
}

/** The right way: the title is a value, so quotes in it are just characters. */
export async function findByTitle(conn, title) {
  const [rows] = await conn.execute(`SELECT ${COLUMNS} FROM ${TABLE} WHERE title = ? ORDER BY id`, [title]);
  return rows.map(Book.fromRow);
}

/** DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself. */
export const unsafeSql = (title) => `SELECT id FROM ${TABLE} WHERE title = '${title}'`;

export async function findByTitleUnsafe(conn, title) {
  const [rows] = await conn.query(unsafeSql(title));
  return rows.length;
}

export async function booksByAuthor(conn, authorLike) {
  const [rows] = await conn.execute(`SELECT ${COLUMNS} FROM ${TABLE} WHERE author LIKE ? ORDER BY year, id`, [authorLike]);
  return rows.map(Book.fromRow);
}

export async function countBooks(conn) {
  const [rows] = await conn.query(`SELECT COUNT(*) AS n FROM ${TABLE}`);
  return rows[0].n;
}

// ---------------------------------------------------------------------------
// 4. Transactions and 5. error handling
// ---------------------------------------------------------------------------

/** All or nothing. MySQL keeps the transaction open after an error, so WE roll back. */
export async function addBooksAtomically(conn, books) {
  await conn.beginTransaction();
  try {
    for (const b of books) await addBook(conn, b);
    await conn.commit();
  } catch (err) {
    await conn.rollback().catch(() => {}); // a lost connection cannot roll back either: report err
    throw err;
  }
}

/** Match on the error code, not on the message text. */
export const isUniqueViolation = (err) => err?.code === 'ER_DUP_ENTRY' && err.errno === 1062;

/** Only the failing statement is undone; the row inserted before it is still in the transaction. */
export async function statementLevelRollback(conn) {
  const seen = [];
  await conn.beginTransaction();
  await addBook(conn, new Book({ isbn: '9780201633610', title: 'Design Patterns', author: 'Erich Gamma', year: 1994, price: '54.99' }));
  try {
    await addBook(conn, BOOKS[0]);
  } catch {
    seen.push('second insert failed with a duplicate');
  }
  seen.push(`inside the transaction the first insert survived: ${await countBooks(conn)} books`);
  await conn.rollback();
  seen.push(`after rollback: ${await countBooks(conn)} books`);
  return seen;
}

// ---------------------------------------------------------------------------
// 6. Connection pool
// ---------------------------------------------------------------------------

/**
 * connectionLimit: connections at most. waitForConnections:false makes a full pool fail at once;
 * with the default (true) callers queue (queueLimit 0 = no limit) and wait without a timeout.
 */
export function makePool(limit = 2, wait = false) {
  return mysql.createPool({ ...settings(), database: DATABASE, connectionLimit: limit,
    waitForConnections: wait, enableKeepAlive: true });
}

export async function sessionsUsed(pool, borrows) {
  const ids = new Set();
  for (let i = 0; i < borrows; i++) {
    const conn = await pool.getConnection();
    try {
      const [rows] = await conn.query('SELECT CONNECTION_ID() AS id');
      ids.add(rows[0].id);
    } finally {
      conn.release(); // back to the pool; forget this and the pool runs dry
    }
  }
  return ids.size;
}

export async function exhaustPool(pool, limit) {
  const held = await Promise.all(Array.from({ length: limit }, () => pool.getConnection()));
  try {
    (await pool.getConnection()).release();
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
  await reset();
  let conn = await connect();
  try {
    const [rows] = await conn.query('SELECT DATABASE() AS db, CURRENT_USER() AS usr, VERSION() AS v');
    p(`  connected to database ${rows[0].db} as ${rows[0].usr}`);
    p(`  server major version: ${rows[0].v.split('.').slice(0, 2).join('.')}`);
    const [[ac]] = await conn.query('SELECT @@autocommit AS a');
    p(`  autocommit by default: ${ac.a === 1} (each statement commits unless you begin a transaction)`);
  } finally {
    await conn.end();
  }
  p('  closed in finally: end() resolved');

  conn = await connect();
  try {
    p('== 2. parameterised queries');
    p(`  first insert returned id ${await addBook(conn, BOOKS[0])}`);
    p(`  VALUES ? inserted ${await addBooks(conn, BOOKS.slice(1))} more in one statement`);
    p(`  title with a quote, as a parameter: ${(await findByTitle(conn, BOOKS[2].title)).length} row`);
    p(`  string concatenation builds: ${unsafeSql(INJECTION)}`);
    p(`    -> ${await findByTitleUnsafe(conn, INJECTION)} rows: every book leaked (SQL injection)`);
    p(`  parameterised, same input: ${(await findByTitle(conn, INJECTION)).length} rows`);
    try {
      await conn.query("SELECT 1; DROP TABLE books");
    } catch (err) {
      p(`  stacked statements are refused (multipleStatements off): ${err.code}`);
    }

    p('== 3. rows into a class');
    for (const b of await booksByAuthor(conn, '%')) p(`  ${describe(b)}`);
    p(`  ${(await booksByAuthor(conn, 'Martin%'))[0]}`);
    const [[raw]] = await conn.query(`SELECT price, COUNT(*) OVER () AS n FROM ${TABLE} WHERE id = 2`);
    p(`  raw types from mysql2: price ${typeof raw.price} '${raw.price}', COUNT(*) ${typeof raw.n} ${raw.n}`);

    p('== 4. transactions');
    try {
      await addBooksAtomically(conn, [REFACTORING, BOOKS[1]]); // duplicate isbn: all must go
    } catch (err) {
      if (!isUniqueViolation(err)) throw err;
      p(`  batch with a duplicate rolled back: still ${await countBooks(conn)} books`);
    }
    await addBooksAtomically(conn, [REFACTORING, CLEAN_CODE]);
    p(`  clean batch committed: now ${await countBooks(conn)} books`);
    p('  note: the failed batch still used AUTO_INCREMENT values, so ids have a gap');

    p('== 5. error handling');
    try {
      await addBook(conn, BOOKS[0]);
    } catch (err) {
      p(`  ${err.code}: errno ${err.errno}, sqlState ${err.sqlState}, ${err.sqlMessage}`);
      p(`  isUniqueViolation: ${isUniqueViolation(err)}`);
    }
    for (const line of await statementLevelRollback(conn)) p(`  ${line}`);
  } finally {
    await conn.end();
  }

  p('== 6. connection pool (mysql2 createPool)');
  const pool = makePool(2);
  try {
    p(`  5 borrows were served by at most 2 server sessions: ${(await sessionsUsed(pool, 5)) <= 2}`);
    p(`  borrowing a third with connectionLimit=2: ${await exhaustPool(pool, 2)}`);
    const [rows] = await pool.query(`SELECT COUNT(*) AS n FROM ${TABLE}`); // borrow + release in one call
    p(`  pool.query() for one-off statements: ${rows[0].n} books`);
  } finally {
    await pool.end();
  }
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
