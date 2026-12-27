// Connecting a Node.js application to SQL Server with mssql (on tedious): ConnectionPool, inputs, transactions.
//
// What this lesson teaches
//   1. connection settings from environment variables; with mssql the ConnectionPool IS the
//      connection object: connect() once at startup, close() at shutdown;
//   2. parameterised queries (request.input + @name) and WHY string concatenation is a bug;
//   3. rows into a class (Book.fromRow), and why DECIMAL needs care in JavaScript;
//   4. a transaction (sql.Transaction), and what SET XACT_ABORT ON changes;
//   5. error handling: a unique violation is a RequestError with err.number 2627 (2601 for an index);
//   6. pool sizing (pool.max) and what happens when every connection is busy.
//
// The data: one dbo.books table in the database t_connect_nodejs (dropped and recreated each run).
//
// Gotchas worth remembering
//   - request.input(name, type, value) sends the value as a typed parameter of sp_executesql: the
//     server never parses it as SQL. Declare the type; leaving it out makes mssql guess.
//   - tedious returns DECIMAL and MONEY as JavaScript numbers (floats). 39.99 prints fine but is not
//     exact: convert to text in SQL (or use integer cents) when the exact value matters.
//   - encrypt: true is the default and SQL Server's container uses a self-signed certificate, so a
//     local setup needs trustServerCertificate: true. settings() sets it for this computer only:
//     against any other server it would accept an impostor's certificate as well.
//   - Do not use the global sql.connect() helper in an application: it hides one shared pool behind
//     module state. Create your own ConnectionPool and pass it around.
//   - Without XACT_ABORT a constraint error undoes only its statement and the transaction stays open.
//
// Run it (from databases/connect/nodejs, after npm ci, SQL Server running):
//   node sqlserver.js
//   MSSQL_HOST=db.example.com MSSQL_PASSWORD=secret node sqlserver.js
//
// Author: Animesh Kumar Dubey

import { fileURLToPath } from 'node:url';
import sql from 'mssql';
import { BOOKS, Book, CLEAN_CODE, INJECTION, REFACTORING, describe, printer } from './books.js';

export const DATABASE = 't_connect_nodejs';
const TABLE = 'dbo.books';
// CONVERT to text: the exact decimal reaches JavaScript as '39.99', not as a float.
const COLUMNS = 'id, isbn, title, author, year, CONVERT(varchar(12), price) AS price';
export const UNIQUE_CONSTRAINT = 2627;
export const UNIQUE_INDEX = 2601;

// ---------------------------------------------------------------------------
// 1. Settings and the pool
// ---------------------------------------------------------------------------

/** Connection settings from the environment, with the docker-compose values as defaults. */
export function settings(env = process.env, database = DATABASE) {
  const server = env.MSSQL_HOST ?? 'localhost';
  return {
    server,
    port: Number(env.MSSQL_PORT ?? 1433),
    user: env.MSSQL_USER ?? 'sa',
    password: env.MSSQL_PASSWORD ?? 'Tutorial_Pass1',
    database,
    options: { encrypt: true, trustServerCertificate: ['localhost', '127.0.0.1', '::1'].includes(server), appName: 't_connect_nodejs' },
  };
}

export const safeUrl = (s) => `mssql://${s.user}:***@${s.server}:${s.port}/${s.database}`;

/** A connected pool. pool.max: connections at most; acquireTimeoutMillis: how long a request waits. */
export async function connect({ database = DATABASE, max = 10, acquireTimeoutMillis = 15_000 } = {}) {
  const pool = new sql.ConnectionPool({ ...settings(process.env, database), pool: { min: 0, max, acquireTimeoutMillis } });
  return pool.connect();
}

/** Create the lesson's database and an empty books table (drops only our own table). */
export async function reset() {
  const master = await connect({ database: 'master' });
  try {
    await master.request().query(`IF DB_ID('${DATABASE}') IS NULL CREATE DATABASE [${DATABASE}]`);
  } finally {
    await master.close();
  }
  const pool = await connect();
  try {
    await pool.request().batch(`DROP TABLE IF EXISTS ${TABLE};
      CREATE TABLE ${TABLE} (
        id     INT           IDENTITY(1,1) PRIMARY KEY,
        isbn   VARCHAR(13)   NOT NULL CONSTRAINT books_isbn_key UNIQUE,
        title  NVARCHAR(200) NOT NULL,
        author NVARCHAR(100) NOT NULL,
        year   INT           NOT NULL,
        price  DECIMAL(6,2)  NOT NULL)`);
  } finally {
    await pool.close();
  }
}

// ---------------------------------------------------------------------------
// 2. Parameterised queries and 3. rows into a class
// ---------------------------------------------------------------------------

/** A request with the five typed inputs of a book. `on` is a pool or a transaction. */
function bookRequest(on, b) {
  return new sql.Request(on)
    .input('isbn', sql.VarChar(13), b.isbn)
    .input('title', sql.NVarChar(200), b.title)
    .input('author', sql.NVarChar(100), b.author)
    .input('year', sql.Int, b.year)
    .input('price', sql.Decimal(6, 2), b.price);
}

/** OUTPUT INSERTED.id returns the identity value in the same round trip. */
export async function addBook(on, b) {
  const { recordset } = await bookRequest(on, b).query(
    `INSERT INTO ${TABLE} (isbn, title, author, year, price) OUTPUT INSERTED.id VALUES (@isbn, @title, @author, @year, @price)`);
  return recordset[0].id;
}

/** A PreparedStatement is prepared once and executed per row; it holds one connection until unprepare. */
export async function addBooks(pool, books) {
  const ps = new sql.PreparedStatement(pool);
  ps.input('isbn', sql.VarChar(13)).input('title', sql.NVarChar(200)).input('author', sql.NVarChar(100))
    .input('year', sql.Int).input('price', sql.Decimal(6, 2));
  await ps.prepare(`INSERT INTO ${TABLE} (isbn, title, author, year, price) VALUES (@isbn, @title, @author, @year, @price)`);
  let count = 0;
  try {
    for (const b of books) count += (await ps.execute({ ...b })).rowsAffected[0];
  } finally {
    await ps.unprepare();
  }
  return count;
}

/** The right way: @title is a typed parameter, so quotes in the value are just characters. */
export async function findByTitle(on, title) {
  const { recordset } = await new sql.Request(on).input('title', sql.NVarChar(200), title)
    .query(`SELECT ${COLUMNS} FROM ${TABLE} WHERE title = @title ORDER BY id`);
  return recordset.map(Book.fromRow);
}

/** DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself. */
export const unsafeSql = (title) => `SELECT id FROM ${TABLE} WHERE title = '${title}'`;

export async function findByTitleUnsafe(on, title) {
  return (await new sql.Request(on).query(unsafeSql(title))).recordset.length;
}

export async function booksByAuthor(on, authorLike) {
  const { recordset } = await new sql.Request(on).input('pattern', sql.NVarChar(100), authorLike)
    .query(`SELECT ${COLUMNS} FROM ${TABLE} WHERE author LIKE @pattern ORDER BY year, id`);
  return recordset.map(Book.fromRow);
}

export async function countBooks(on) {
  return (await new sql.Request(on).query(`SELECT COUNT(*) AS n FROM ${TABLE}`)).recordset[0].n;
}

// ---------------------------------------------------------------------------
// 4. Transactions and 5. error handling
// ---------------------------------------------------------------------------

/** All or nothing. Every request inside must be created on the transaction, not on the pool. */
export async function addBooksAtomically(pool, books) {
  const tx = new sql.Transaction(pool);
  await tx.begin();
  try {
    for (const b of books) await addBook(tx, b);
    await tx.commit();
  } catch (err) {
    // After XACT_ABORT or a deadlock the server has rolled back already, and rollback() fails too
    // (EABORT). The first error is the one the caller must see.
    await tx.rollback().catch(() => {});
    throw err;
  }
}

/** 2627: UNIQUE or PRIMARY KEY constraint; 2601: unique index. Match on the number. */
export const isUniqueViolation = (err) => err instanceof sql.RequestError && [UNIQUE_CONSTRAINT, UNIQUE_INDEX].includes(err.number);

/**
 * The same failing pair of inserts with XACT_ABORT OFF (default) and ON. It runs on its own pool
 * of one connection, closed at the end, because SET options stay on a connection after it goes
 * back to a pool and would leak into the next borrower.
 */
export async function xactAbortDifference() {
  const seen = [];
  const extra = new Book({ isbn: '9780201633610', title: 'Design Patterns', author: 'Erich Gamma', year: 1994, price: '54.99' });
  const pool = await connect({ max: 1 });
  try {
    for (const setting of ['OFF', 'ON']) {
      const tx = new sql.Transaction(pool);
      let abortedByServer = false;
      tx.on('rollback', (aborted) => { abortedByServer = aborted; }); // mssql noticed XACT_ABORT's rollback
      await tx.begin();
      await new sql.Request(tx).batch(`SET XACT_ABORT ${setting}`);
      await addBook(tx, extra);
      try {
        await addBook(tx, BOOKS[0]);
      } catch {
        // expected: duplicate isbn
      }
      if (abortedByServer) {
        seen.push(`XACT_ABORT ${setting}: the server rolled back the whole transaction, books: ${await countBooks(pool)}`);
      } else {
        seen.push(`XACT_ABORT ${setting}: transaction still open, books visible inside it: ${await countBooks(tx)}`);
        await tx.rollback();
      }
    }
    seen.push(`after rollback: ${await countBooks(pool)} books`);
  } finally {
    await pool.close();
  }
  return seen;
}

// ---------------------------------------------------------------------------
// 6. Pool sizing
// ---------------------------------------------------------------------------

export async function sessionsUsed(pool, borrows) {
  const spids = new Set();
  for (let i = 0; i < borrows; i++) {
    spids.add((await pool.request().query('SELECT @@SPID AS spid')).recordset[0].spid); // borrowed and released per request
  }
  return spids.size;
}

/** Hold every connection (an open transaction keeps its connection), then send one more request. */
export async function exhaustPool(pool, max) {
  const held = [];
  for (let i = 0; i < max; i++) {
    const tx = new sql.Transaction(pool);
    await tx.begin();
    held.push(tx);
  }
  try {
    await pool.request().query('SELECT 1');
    return 'got a connection (unexpected)';
  } catch (err) {
    return `${err.constructor.name}: ${err.message.split(':')[0]}`;
  } finally {
    for (const tx of held) await tx.rollback();
  }
}

// ---------------------------------------------------------------------------
// The walkthrough
// ---------------------------------------------------------------------------

export async function demo(out) {
  const p = printer(out);
  p('== 1. connect and close');
  await reset();
  let pool = await connect();
  try {
    const { recordset } = await pool.request().query(
      "SELECT DB_NAME() AS db, SUSER_SNAME() AS usr, CAST(SERVERPROPERTY('ProductMajorVersion') AS INT) AS major");
    p(`  connected to database ${recordset[0].db} as ${recordset[0].usr}`);
    p(`  server major version: ${recordset[0].major} (16 = SQL Server 2022)`);
    p(`  pool connected: ${pool.connected}`);
  } finally {
    await pool.close();
  }
  p(`  closed in finally: connected = ${pool.connected}`);

  pool = await connect();
  try {
    p('== 2. parameterised queries');
    p(`  first insert returned id ${await addBook(pool, BOOKS[0])}`);
    p(`  prepared statement inserted ${await addBooks(pool, BOOKS.slice(1))} more`);
    p(`  title with a quote, as a parameter: ${(await findByTitle(pool, BOOKS[2].title)).length} row`);
    p(`  string concatenation builds: ${unsafeSql(INJECTION)}`);
    p(`    -> ${await findByTitleUnsafe(pool, INJECTION)} rows: every book leaked (SQL injection)`);
    p(`  parameterised, same input: ${(await findByTitle(pool, INJECTION)).length} rows`);

    p('== 3. rows into a class');
    for (const b of await booksByAuthor(pool, '%')) p(`  ${describe(b)}`);
    p(`  ${(await booksByAuthor(pool, 'Martin%'))[0]}`);
    const raw = (await pool.request().query(`SELECT price FROM ${TABLE} WHERE id = 1`)).recordset[0].price;
    p(`  raw DECIMAL(6,2) from tedious: ${typeof raw} ${raw} (the .00 is gone: it is a float)`);

    p('== 4. transactions');
    try {
      await addBooksAtomically(pool, [REFACTORING, BOOKS[1]]); // duplicate isbn: all must go
    } catch (err) {
      if (!isUniqueViolation(err)) throw err;
      p(`  batch with a duplicate rolled back: still ${await countBooks(pool)} books`);
    }
    await addBooksAtomically(pool, [REFACTORING, CLEAN_CODE]);
    p(`  clean batch committed: now ${await countBooks(pool)} books`);
    p('  note: the failed batch still used IDENTITY values, so ids have a gap');

    p('== 5. error handling');
    try {
      await addBook(pool, BOOKS[0]);
    } catch (err) {
      p(`  ${err.constructor.name}: number ${err.number}, ${err.message.split('. ')[0]}.`);
      p(`  isUniqueViolation: ${isUniqueViolation(err)}`);
    }
    for (const line of await xactAbortDifference()) p(`  ${line}`);
  } finally {
    await pool.close();
  }

  p('== 6. connection pool (mssql ConnectionPool)');
  pool = await connect({ max: 2, acquireTimeoutMillis: 200 });
  try {
    p(`  5 requests were served by at most 2 server sessions: ${(await sessionsUsed(pool, 5)) <= 2}`);
    p(`  a request while both are busy: ${await exhaustPool(pool, 2)}`);
  } finally {
    await pool.close();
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
