// Unit tests for the Node.js connect lessons: no database needed.
//
// Settings read from the environment with the docker-compose defaults, passwords masked in log
// URLs, the unsafe SQL builder really building an injectable string, row and document mapping,
// and error classification on hand-made errors.
//
// Author: Animesh Kumar Dubey

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { describe, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import sql from 'mssql';
import { MongoBulkWriteError, MongoServerError } from 'mongodb';
import { BOOKS, Book, collector, maskPassword, printer } from '../../books.js';
import * as mongodb from '../../mongodb.js';
import * as mysql from '../../mysql.js';
import * as oracle from '../../oracle.js';
import * as postgresql from '../../postgresql.js';
import * as redis from '../../redis.js';
import * as sqlserver from '../../sqlserver.js';
import { selectedDbs, skipUnless } from '../helpers.js';

const SQL = { postgresql, mysql, oracle, sqlserver };

describe('settings come from the environment', () => {
  test('postgresql', () => {
    assert.equal(postgresql.settings({}).port, 5432);
    const s = postgresql.settings({ PG_HOST: 'db', PG_PORT: '6543', PG_PASSWORD: 's3cret' });
    assert.equal(s.host, 'db');
    assert.equal(s.port, 6543);
    assert.ok(!postgresql.safeUrl(s).includes('s3cret'));
  });

  test('mysql', () => {
    assert.equal(mysql.settings({}).host, '127.0.0.1');
    const s = mysql.settings({ MYSQL_PORT: '3307', MYSQL_PASSWORD: 's3cret' });
    assert.equal(s.port, 3307);
    assert.ok(!mysql.safeUrl(s).includes('s3cret'));
    assert.equal(s.allowPublicKeyRetrieval, true);
    assert.equal(mysql.settings({ MYSQL_HOST: 'db.example.com' }).allowPublicKeyRetrieval, false);
  });

  test('oracle builds an Easy Connect string', () => {
    assert.equal(oracle.settings({}).connectString, 'localhost:1521/FREEPDB1');
    const s = oracle.settings({ ORACLE_HOST: 'db', ORACLE_SERVICE: 'ORCLPDB1', ORACLE_PASSWORD: 's3cret' });
    assert.equal(s.connectString, 'db:1521/ORCLPDB1');
    assert.ok(!oracle.safeUrl(s).includes('s3cret'));
  });

  test('sqlserver trusts a self-signed certificate on this computer only', () => {
    const s = sqlserver.settings({ MSSQL_PORT: '1434', MSSQL_PASSWORD: 's3cret' });
    assert.equal(s.port, 1434);
    assert.equal(s.options.encrypt, true);
    assert.equal(s.options.trustServerCertificate, true);
    const remote = sqlserver.settings({ MSSQL_HOST: 'db.example.com' });
    assert.equal(remote.options.encrypt, true);
    assert.equal(remote.options.trustServerCertificate, false);
    assert.ok(!sqlserver.safeUrl(s).includes('s3cret'));
  });

  test('mongodb and redis URLs, password masked', () => {
    assert.equal(mongodb.url({}), mongodb.DEFAULT_URL);
    assert.equal(redis.url({ REDIS_URL: 'redis://x:1/0' }), 'redis://x:1/0');
    assert.equal(maskPassword('mongodb://app:pw@h:27017/?replicaSet=rs0'), 'mongodb://app:***@h:27017/?replicaSet=rs0');
    assert.equal(maskPassword('redis://:pw@h:6379/0'), 'redis://:***@h:6379/0');
  });
});

describe('string concatenation is injectable', () => {
  for (const [name, lesson] of Object.entries(SQL)) {
    test(name, () => {
      assert.match(lesson.unsafeSql("x' OR '1'='1"), /WHERE title = 'x' OR '1'='1'$/);
    });
  }
  test('redis Lua text', () => {
    assert.ok(redis.unsafeScript("Hacker's").includes("'Hacker's'"));
    assert.ok(redis.ADD_UNIQUE.includes('KEYS[1]') && redis.ADD_UNIQUE.includes('ARGV[5]'));
  });
});

describe('rows and documents become Book objects', () => {
  test('fromRow lower-cases Oracle column names and keeps prices as strings', () => {
    const b = Book.fromRow({ ID: 2, ISBN: '1', TITLE: 't', AUTHOR: 'a', YEAR: 2017, PRICE: '39.99' });
    assert.equal(b.id, 2);
    assert.equal(b.price, '39.99');
    assert.ok(Object.isFrozen(b));
  });

  test('mongodb stores Decimal128 and converts back', () => {
    const doc = mongodb.toDocument(BOOKS[1]);
    assert.equal(doc.price._bsontype, 'Decimal128');
    assert.deepEqual(mongodb.fromDocument(doc), BOOKS[1]);
  });

  test('mongodb escapes regex metacharacters', () => {
    assert.equal(mongodb.escapeRegex('.*(a)'), '\\.\\*\\(a\\)');
  });

  test('mongodb safe filter rejects an object before touching the server', async () => {
    await assert.rejects(mongodb.findByTitle(null, { $ne: null }), TypeError);
  });

  test('redis hashes are strings and convert back', () => {
    const h = redis.toHash(BOOKS[0]);
    assert.ok(Object.values(h).every((v) => typeof v === 'string'));
    assert.deepEqual(redis.fromHash(h), BOOKS[0]);
    assert.equal(redis.key('book', '1'), 't_connect_nodejs:book:1');
  });
});

describe('unique violations are recognised by code', () => {
  test('postgresql', () => {
    assert.ok(postgresql.isUniqueViolation({ code: '23505' }));
    assert.ok(!postgresql.isUniqueViolation({ code: '23503' }));
  });
  test('mysql', () => {
    assert.ok(mysql.isUniqueViolation({ code: 'ER_DUP_ENTRY', errno: 1062 }));
    assert.ok(!mysql.isUniqueViolation({ code: 'ER_NO_REFERENCED_ROW_2', errno: 1452 }));
  });
  test('oracle', () => {
    assert.ok(oracle.isUniqueViolation({ errorNum: 1 }));
    assert.ok(!oracle.isUniqueViolation({ errorNum: 2291 }));
  });
  test('sqlserver', () => {
    const err = new sql.RequestError('Violation of UNIQUE KEY constraint', 'EREQUEST');
    err.number = 2627;
    assert.ok(sqlserver.isUniqueViolation(err));
    err.number = 547;
    assert.ok(!sqlserver.isUniqueViolation(err));
  });
  test('mongodb', () => {
    assert.ok(mongodb.isUniqueViolation(new MongoServerError({ message: 'E11000', code: 11000 })));
    assert.ok(!mongodb.isUniqueViolation(new MongoServerError({ message: 'other', code: 2 })));
    assert.equal(typeof MongoBulkWriteError, 'function');
  });
});

describe('a rollback that fails does not hide the first error', () => {
  for (const [name, lesson] of Object.entries({ postgresql, mysql, oracle })) {
    test(name, async () => {
      const lost = async () => { throw new Error('connection is closed'); };
      const conn = {
        beginTransaction: async () => {},
        query: async (text) => { if (text === 'ROLLBACK') await lost(); if (text !== 'BEGIN') throw new Error('first error'); },
        execute: async () => { throw new Error('first error'); },
        rollback: lost,
      };
      await assert.rejects(lesson.addBooksAtomically(conn, BOOKS), { message: 'first error' });
    });
  }
});

test('redis: a server that cannot be reached is reported, not silently retried', async () => {
  const child = spawn(process.execPath, [fileURLToPath(new URL('../../redis.js', import.meta.url))],
    { env: { ...process.env, REDIS_URL: 'redis://127.0.0.1:1/0' } });
  try {
    const [text] = await once(child.stderr.setEncoding('utf8'), 'data', { signal: AbortSignal.timeout(10_000) });
    assert.match(text, /ECONNREFUSED/);
  } finally {
    child.kill();
  }
});

describe('helpers', () => {
  test('printer writes lines to any writable', () => {
    const out = collector();
    printer(out)('hello');
    assert.equal(out.text(), 'hello\n');
  });
  test('DBS selects databases and skips the rest', () => {
    assert.deepEqual(selectedDbs({ DBS: 'redis, mysql' }), ['redis', 'mysql']);
    assert.equal(selectedDbs({}).length, 6);
    assert.equal(typeof skipUnless('postgresql'), selectedDbs().includes('postgresql') ? 'boolean' : 'string');
  });
});
