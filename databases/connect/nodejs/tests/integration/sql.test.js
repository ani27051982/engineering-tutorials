// Integration tests for the four SQL lessons (postgresql.js, mysql.js, oracle.js, sqlserver.js):
// the same facts checked through four drivers, each against an empty books table.
//
// Author: Animesh Kumar Dubey

import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, test } from 'node:test';
import { BOOKS, Book, INJECTION, REFACTORING } from '../../books.js';
import * as mysql from '../../mysql.js';
import * as oracle from '../../oracle.js';
import * as postgresql from '../../postgresql.js';
import * as sqlserver from '../../sqlserver.js';
import { skipUnless } from '../helpers.js';

/**
 * How to open and empty each database. `conn` is a connection (a pool for mssql, where the pool is
 * the connection object); `rollback` undoes an open transaction between tests where needed.
 */
const SETUP = {
  postgresql: {
    lesson: postgresql,
    open: () => postgresql.connect(),
    empty: (c) => postgresql.reset(c),
    close: (c) => c.end(),
  },
  mysql: {
    lesson: mysql,
    open: async () => { await mysql.reset(); return mysql.connect(); },
    empty: async (c) => { await c.query('TRUNCATE TABLE books'); },
    close: (c) => c.end(),
  },
  oracle: {
    lesson: oracle,
    open: () => oracle.connect(),
    empty: (c) => oracle.reset(c),
    close: (c) => c.close(),
  },
  sqlserver: {
    lesson: sqlserver,
    open: async () => { await sqlserver.reset(); return sqlserver.connect(); },
    empty: async (c) => { await c.request().batch('TRUNCATE TABLE dbo.books'); },
    close: (c) => c.close(),
  },
};

for (const [db, { lesson, open, empty, close }] of Object.entries(SETUP)) {
  describe(db, { skip: skipUnless(db) }, () => {
    let conn;
    before(async () => { conn = await open(); });
    after(async () => { await close(conn); });
    beforeEach(async () => { await empty(conn); });

    test('insert returns generated ids and the bulk insert adds the rest', async () => {
      assert.equal(await lesson.addBook(conn, BOOKS[0]), 1);
      assert.equal(await lesson.addBooks(conn, BOOKS.slice(1)), 3);
      assert.equal(await lesson.countBooks(conn), 4);
    });

    test('parameters are values; concatenated strings are injectable', async () => {
      await lesson.addBooks(conn, BOOKS);
      assert.equal(await lesson.findByTitleUnsafe(conn, INJECTION), 4);
      assert.deepEqual(await lesson.findByTitle(conn, INJECTION), []);
      const [found] = await lesson.findByTitle(conn, "Hacker's Delight");
      assert.equal(found.author, 'Henry S. Warren');
    });

    test('rows become Book objects with exact string prices', async () => {
      await lesson.addBooks(conn, BOOKS);
      const books = await lesson.booksByAuthor(conn, '%');
      assert.deepEqual(books.map((b) => b.year), [2012, 2017, 2018, 2022]);
      assert.ok(books.every((b) => b instanceof Book && typeof b.price === 'string'));
      assert.equal(books[1].price, '39.99');
    });

    test('a failed batch leaves nothing behind', async () => {
      await lesson.addBooks(conn, BOOKS.slice(0, 1));
      if (db === 'oracle') await conn.commit();
      await assert.rejects(lesson.addBooksAtomically(conn, [REFACTORING, BOOKS[0]]), (err) => lesson.isUniqueViolation(err));
      assert.equal(await lesson.countBooks(conn), 1);
      await lesson.addBooksAtomically(conn, [REFACTORING]);
      assert.equal(await lesson.countBooks(conn), 2);
    });

    test('a duplicate isbn is the driver\'s unique violation', async () => {
      await lesson.addBook(conn, BOOKS[0]);
      await assert.rejects(lesson.addBook(conn, BOOKS[0]), (err) => lesson.isUniqueViolation(err));
      if (db === 'oracle') await conn.rollback();
    });

    test('titles hold 200 characters in any script', async () => {
      // Oracle's VARCHAR2(200) means 200 bytes unless it says CHAR; SQL Server's VARCHAR would store ?
      for (const [isbn, title] of [['9780000000001', 'é'.repeat(200)], ['9780000000002', '日本語の本'.repeat(40)]]) {
        await lesson.addBook(conn, new Book({ isbn, title, author: 'Émile Zola', year: 2020, price: '10.50' }));
        const [found] = await lesson.findByTitle(conn, title);
        assert.deepEqual([found.isbn, found.title, found.author], [isbn, title, 'Émile Zola']);
      }
      if (db === 'oracle') await conn.rollback();
    });

    test('a pool reuses sessions, refuses when full and recovers', async () => {
      const pool = db === 'sqlserver' ? await sqlserver.connect({ max: 2, acquireTimeoutMillis: 200 }) : await lesson.makePool(2);
      try {
        assert.ok((await lesson.sessionsUsed(pool, 5)) <= 2);
        assert.notEqual(await lesson.exhaustPool(pool, 2), 'got a connection (unexpected)');
        assert.ok((await lesson.sessionsUsed(pool, 3)) <= 2); // the held connections came back
      } finally {
        if (db === 'postgresql' || db === 'mysql') await pool.end();
        else if (db === 'oracle') await pool.close(0);
        else await pool.close();
      }
    });
  });
}

describe('where the databases differ after an error', () => {
  test('postgresql refuses every statement after an error until ROLLBACK', { skip: skipUnless('postgresql') }, async () => {
    const c = await postgresql.connect();
    try {
      await postgresql.reset(c);
      await postgresql.addBooks(c, BOOKS);
      assert.deepEqual(await postgresql.abortedTransactionGotcha(c), [
        'insert failed: 23505', 'next SELECT failed: 25P02 (in_failed_sql_transaction)', 'after rollback: 4 books']);
    } finally {
      await c.end();
    }
  });

  test('mysql: a server that has not seen this password yet lets us in', { skip: skipUnless('mysql') }, async () => {
    // caching_sha2_password keeps the passwords it has checked in memory; FLUSH PRIVILEGES empties that
    // cache, like a fresh start, and then a login without TLS needs the server's public key.
    const c = await mysql.connect(null);
    try {
      await c.query('FLUSH PRIVILEGES');
      await (await mysql.connect(null)).end();
    } finally {
      await c.end();
    }
  });

  test('mysql undoes only the failing statement', { skip: skipUnless('mysql') }, async () => {
    await mysql.reset();
    const c = await mysql.connect();
    try {
      await mysql.addBooks(c, BOOKS);
      const lines = await mysql.statementLevelRollback(c);
      assert.ok(lines.includes('inside the transaction the first insert survived: 5 books'));
      assert.equal(lines.at(-1), 'after rollback: 4 books');
    } finally {
      await c.end();
    }
  });

  test('oracle undoes only the failing statement', { skip: skipUnless('oracle') }, async () => {
    const c = await oracle.connect();
    try {
      await oracle.reset(c);
      await oracle.addBooks(c, BOOKS);
      await c.commit();
      const lines = await oracle.statementLevelRollback(c);
      assert.ok(lines.includes('inside the transaction the first insert survived: 5 books'));
      assert.equal(lines.at(-1), 'after rollback: 4 books');
    } finally {
      await c.close();
    }
  });

  test('sqlserver: XACT_ABORT ON rolls back the whole transaction', { skip: skipUnless('sqlserver') }, async () => {
    await sqlserver.reset();
    const pool = await sqlserver.connect();
    try {
      await sqlserver.addBooks(pool, BOOKS);
      assert.deepEqual(await sqlserver.xactAbortDifference(), [
        'XACT_ABORT OFF: transaction still open, books visible inside it: 5',
        'XACT_ABORT ON: the server rolled back the whole transaction, books: 4',
        'after rollback: 4 books']);
    } finally {
      await pool.close();
    }
  });

  test('sqlserver: a rollback by the server does not hide the error that caused it', { skip: skipUnless('sqlserver') }, async () => {
    await sqlserver.reset();
    const pool = await sqlserver.connect({ max: 1 });
    try {
      await sqlserver.addBooks(pool, BOOKS);
      await pool.request().batch('SET XACT_ABORT ON'); // on the pool's only connection
      await assert.rejects(sqlserver.addBooksAtomically(pool, [REFACTORING, BOOKS[0]]), (err) => sqlserver.isUniqueViolation(err));
      assert.equal(await sqlserver.countBooks(pool), 4);
    } finally {
      await pool.close();
    }
  });

  test('oracle fetches NUMBER(6,2) as an exact string only with the type handler', { skip: skipUnless('oracle') }, async () => {
    const c = await oracle.connect();
    try {
      await oracle.reset(c);
      await oracle.addBook(c, BOOKS[1]);
      const [b] = await oracle.booksByAuthor(c, 'Martin%');
      assert.equal(b.price, '39.99');
      const plain = (await c.execute(`SELECT price FROM ${oracle.TABLE}`)).rows[0][0];
      assert.equal(typeof plain, 'number');
    } finally {
      await c.close();
    }
  });
});
