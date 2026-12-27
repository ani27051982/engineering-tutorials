// Connecting a Node.js application to Oracle Database with node-oracledb (thin mode): binds, commits, pools.
//
// What this lesson teaches
//   1. connection settings from environment variables; getConnection, and ALWAYS close() in a finally;
//   2. bind variables (:name) and WHY string concatenation is a bug;
//   3. rows into a class (outFormat OBJECT + Book.fromRow), NUMBER(6,2) fetched as a string;
//   4. a transaction: Oracle never autocommits unless you ask (autoCommit option or commit());
//   5. error handling: a unique violation has err.errorNum === 1 (err.code 'ORA-00001');
//   6. oracledb.createPool, and what happens when every connection is busy.
//
// The data: one table T_CONNECT_NODEJS_BOOKS in the connecting user's schema; the
// T_CONNECT_NODEJS_ prefix is this lesson's namespace. Dropped and recreated each run.
//
// Gotchas worth remembering
//   - node-oracledb 6 and later run in "thin" mode by default: pure JavaScript, no Oracle Client
//     libraries to install. Call oracledb.initOracleClient() only if you need thick-mode features.
//   - Rows are ARRAYS by default; ask for outFormat: oracledb.OUT_FORMAT_OBJECT. Column names come
//     back in UPPER CASE.
//   - A NUMBER is fetched as a JavaScript number (a float). For money fetch it as a string with a
//     fetchTypeHandler (below). Oracle keeps no trailing zeros: 45.00 comes back as '45'.
//   - VARCHAR2(200) holds 200 BYTES by default: 200 letters é need 400 in UTF-8 and fail with
//     ORA-12899. Write VARCHAR2(200 CHAR) for text that people type.
//   - Bind variables let Oracle reuse the parsed statement and its plan (soft parse); literals in
//     the SQL text force a hard parse for every new value.
//   - A pool's getConnection waits up to queueTimeout (60 s by default) when all are busy.
//
// Run it (from databases/connect/nodejs, after npm ci, Oracle running):
//   node oracle.js
//   ORACLE_HOST=db.example.com ORACLE_PASSWORD=secret node oracle.js
//
// Author: Animesh Kumar Dubey

import { fileURLToPath } from 'node:url';
import oracledb from 'oracledb';
import { BOOKS, Book, CLEAN_CODE, INJECTION, REFACTORING, describe, printer } from './books.js';

export const TABLE = 't_connect_nodejs_books';
const SELECT = `SELECT id, isbn, title, author, year, price FROM ${TABLE}`;
const INSERT = `INSERT INTO ${TABLE} (isbn, title, author, year, price) VALUES (:isbn, :title, :author, :year, :price)`;

// ---------------------------------------------------------------------------
// 1. Settings and connections
// ---------------------------------------------------------------------------

/** Connection settings from the environment, with the docker-compose values as defaults. */
export function settings(env = process.env) {
  const host = env.ORACLE_HOST ?? 'localhost';
  const port = Number(env.ORACLE_PORT ?? 1521);
  const service = env.ORACLE_SERVICE ?? 'FREEPDB1';
  return {
    user: env.ORACLE_USER ?? 'system',
    password: env.ORACLE_PASSWORD ?? 'tutorial',
    connectString: `${host}:${port}/${service}`, // Easy Connect: host:port/service_name
  };
}

export const safeUrl = (s) => `oracle://${s.user}:***@${s.connectString}`;

export async function connect() {
  return oracledb.getConnection(settings());
}

/** Options for every query: rows as objects, NUMBER columns with decimals as exact strings. */
export const QUERY = {
  outFormat: oracledb.OUT_FORMAT_OBJECT,
  fetchTypeHandler: (meta) => (meta.dbType === oracledb.DB_TYPE_NUMBER && meta.scale > 0 ? { type: oracledb.STRING } : undefined),
};

/** An empty table. 23ai has DROP TABLE IF EXISTS; older releases needed a PL/SQL block. */
export async function reset(conn) {
  await conn.execute(`DROP TABLE IF EXISTS ${TABLE} PURGE`);
  await conn.execute(`CREATE TABLE ${TABLE} (
      id     NUMBER(10)    GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
      isbn   VARCHAR2(13)  NOT NULL CONSTRAINT ${TABLE}_isbn_key UNIQUE,
      title  VARCHAR2(200 CHAR) NOT NULL,
      author VARCHAR2(100 CHAR) NOT NULL,
      year   NUMBER(4)     NOT NULL,
      price  NUMBER(6,2)   NOT NULL)`); // DDL commits implicitly
}

// ---------------------------------------------------------------------------
// 2. Bind variables and 3. rows into a class
// ---------------------------------------------------------------------------

// price as a number: a string would be converted with the session's NLS decimal separator.
const binds = (b) => ({ isbn: b.isbn, title: b.title, author: b.author, year: b.year, price: Number(b.price) });

/** RETURNING ... INTO an OUT bind gives the identity value without a second query. */
export async function addBook(conn, b) {
  const result = await conn.execute(`${INSERT} RETURNING id INTO :id`,
    { ...binds(b), id: { dir: oracledb.BIND_OUT, type: oracledb.NUMBER } });
  return result.outBinds.id[0];
}

/** executeMany: all rows in one round trip (array DML). */
export async function addBooks(conn, books) {
  const result = await conn.executeMany(INSERT, books.map(binds));
  return result.rowsAffected;
}

/** The right way: :title is a bind variable, so quotes in the value are just characters. */
export async function findByTitle(conn, title) {
  const { rows } = await conn.execute(`${SELECT} WHERE title = :title ORDER BY id`, { title }, QUERY);
  return rows.map(Book.fromRow);
}

/** DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself. */
export const unsafeSql = (title) => `SELECT id FROM ${TABLE} WHERE title = '${title}'`;

export async function findByTitleUnsafe(conn, title) {
  return (await conn.execute(unsafeSql(title))).rows.length;
}

export async function booksByAuthor(conn, authorLike) {
  const { rows } = await conn.execute(`${SELECT} WHERE author LIKE :pattern ORDER BY year, id`, { pattern: authorLike }, QUERY);
  return rows.map(Book.fromRow);
}

export async function countBooks(conn) {
  return (await conn.execute(`SELECT COUNT(*) FROM ${TABLE}`)).rows[0][0];
}

// ---------------------------------------------------------------------------
// 4. Transactions and 5. error handling
// ---------------------------------------------------------------------------

/** All or nothing: commit once at the end, roll back if anything fails. */
export async function addBooksAtomically(conn, books) {
  try {
    for (const b of books) await addBook(conn, b);
    await conn.commit();
  } catch (err) {
    await conn.rollback().catch(() => {}); // a lost connection cannot roll back either: report err
    throw err;
  }
}

/** ORA-00001: unique constraint violated. Match on the number, not the text. */
export const isUniqueViolation = (err) => err?.errorNum === 1;

/** Only the failing statement is undone; the row inserted before it is still in the transaction. */
export async function statementLevelRollback(conn) {
  const seen = [];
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

/** poolMax: sessions at most; queueTimeout: ms a getConnection waits before NJS-040. */
export function makePool(max = 2, queueTimeout = 200) {
  return oracledb.createPool({ ...settings(), poolMin: 1, poolMax: max, poolIncrement: 1, queueTimeout });
}

/** SID plus SERIAL# identifies a session (a SID alone is reused by later sessions). */
export async function sessionsUsed(pool, borrows) {
  const ids = new Set();
  for (let i = 0; i < borrows; i++) {
    const conn = await pool.getConnection();
    try {
      const { rows } = await conn.execute("SELECT sid || ',' || serial# FROM v$session WHERE sid = SYS_CONTEXT('USERENV', 'SID')");
      ids.add(rows[0][0]);
    } finally {
      await conn.close(); // on a pooled connection, close() releases it back to the pool
    }
  }
  return ids.size;
}

export async function exhaustPool(pool, max) {
  const held = await Promise.all(Array.from({ length: max }, () => pool.getConnection()));
  try {
    await (await pool.getConnection()).close();
    return 'got a connection (unexpected)';
  } catch (err) {
    return err.code;
  } finally {
    await Promise.all(held.map((c) => c.close()));
  }
}

// ---------------------------------------------------------------------------
// The walkthrough
// ---------------------------------------------------------------------------

export async function demo(out) {
  const p = printer(out);
  p('== 1. connect and close');
  let conn = await connect();
  try {
    const { rows } = await conn.execute("SELECT SYS_CONTEXT('USERENV', 'CON_NAME') AS pdb, USER AS usr FROM dual", {}, QUERY);
    p(`  connected to pluggable database ${rows[0].PDB} as ${rows[0].USR}`);
    p(`  server major version: ${conn.oracleServerVersionString.split('.')[0]}`);
    p(`  thin mode (no Oracle Client needed): ${oracledb.thin}`);
    p(`  autoCommit by default: ${oracledb.autoCommit}`);
    await reset(conn);
  } finally {
    await conn.close(); // uncommitted work is rolled back on close
  }
  p('  closed in finally: close() resolved');

  conn = await connect();
  try {
    p('== 2. bind variables');
    p(`  first insert returned id ${await addBook(conn, BOOKS[0])}`);
    p(`  executeMany inserted ${await addBooks(conn, BOOKS.slice(1))} more`);
    p(`  title with a quote, as a bind variable: ${(await findByTitle(conn, BOOKS[2].title)).length} row`);
    p(`  string concatenation builds: ${unsafeSql(INJECTION)}`);
    p(`    -> ${await findByTitleUnsafe(conn, INJECTION)} rows: every book leaked (SQL injection)`);
    p(`  bind variable, same input: ${(await findByTitle(conn, INJECTION)).length} rows`);
    await conn.commit();

    p('== 3. rows into a class');
    for (const b of await booksByAuthor(conn, '%')) p(`  ${describe(b)}`);
    p(`  ${(await booksByAuthor(conn, 'Martin%'))[0]}`);
    const plain = (await conn.execute(`SELECT price FROM ${TABLE} WHERE id = 2`)).rows[0][0];
    p(`  without the handler NUMBER(6,2) is a ${typeof plain}; with it a string: '${(await findByTitle(conn, BOOKS[1].title))[0].price}'`);

    p('== 4. transactions');
    try {
      await addBooksAtomically(conn, [REFACTORING, BOOKS[1]]); // duplicate isbn: all must go
    } catch (err) {
      if (!isUniqueViolation(err)) throw err;
      p(`  batch with a duplicate rolled back: still ${await countBooks(conn)} books`);
    }
    await addBooksAtomically(conn, [REFACTORING, CLEAN_CODE]);
    p(`  clean batch committed: now ${await countBooks(conn)} books`);
    p('  note: the failed batch still used identity values, so ids have a gap');

    p('== 5. error handling');
    try {
      await addBook(conn, BOOKS[0]);
    } catch (err) {
      p(`  errorNum ${err.errorNum}: ${err.message.split('\n')[0]}`);
      p(`  isUniqueViolation: ${isUniqueViolation(err)}`);
    }
    await conn.rollback();
    for (const line of await statementLevelRollback(conn)) p(`  ${line}`);
  } finally {
    await conn.close();
  }

  p('== 6. connection pool (oracledb.createPool)');
  const pool = await makePool(2);
  try {
    p(`  5 borrows were served by at most 2 server sessions: ${(await sessionsUsed(pool, 5)) <= 2}`);
    p(`  borrowing a third with poolMax=2: ${await exhaustPool(pool, 2)}`);
  } finally {
    await pool.close(0); // 0: close now, do not wait for borrowed connections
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
