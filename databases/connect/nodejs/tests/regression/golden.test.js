// Regression tests for the Node.js connect lessons: each demo prints exactly its golden output
// (databases/tests/regression/golden/connect-nodejs-<db>.txt), every run prints the same text,
// and named tests guard the mistakes that are easiest to reintroduce.
//
// Rewrite the golden files with `make golden` (GOLDEN_UPDATE=1) after an intended change, then
// review the diff: every line is something the lesson teaches.
//
// Author: Animesh Kumar Dubey

import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import * as mongodb from '../../mongodb.js';
import * as mysql from '../../mysql.js';
import * as oracle from '../../oracle.js';
import * as postgresql from '../../postgresql.js';
import * as redis from '../../redis.js';
import * as sqlserver from '../../sqlserver.js';
import { assertGolden, capture, skipUnless } from '../helpers.js';

const LESSONS = { postgresql, mysql, oracle, sqlserver, mongodb, redis };

for (const [db, lesson] of Object.entries(LESSONS)) {
  describe(db, { skip: skipUnless(db) }, () => {
    test('demo output is unchanged', async () => {
      assertGolden(`connect-nodejs-${db}`, await capture(lesson.demo));
    });

    test('demo is repeatable (namespace reset, nothing random or time-based)', async () => {
      assert.equal(await capture(lesson.demo), await capture(lesson.demo));
    });
  });
}

describe('named regressions', () => {
  for (const db of ['postgresql', 'mysql', 'oracle', 'sqlserver']) {
    test(`${db}: parameterised lookup never regresses to string concatenation`, { skip: skipUnless(db) }, async () => {
      const out = await capture(LESSONS[db].demo);
      assert.match(out, /same input: 0 rows/);
      assert.match(out, /-> 4 rows: every book leaked/);
    });
  }

  test('sqlserver: prices are exact strings, not tedious floats', { skip: skipUnless('sqlserver') }, async () => {
    const out = await capture(sqlserver.demo);
    assert.match(out, /Effective Java by Joshua Bloch \(2018\) 45\.00/); // a float would print 45
  });

  test('oracle: NUMBER(6,2) is fetched through the type handler', { skip: skipUnless('oracle') }, async () => {
    const out = await capture(oracle.demo);
    assert.match(out, /price='39\.99'/);
  });

  test('postgresql: every pooled client is released after a timeout', { skip: skipUnless('postgresql') }, async () => {
    const pool = postgresql.makePool(2);
    try {
      for (let i = 0; i < 3; i++) assert.equal(await postgresql.exhaustPool(pool, 2), 'timeout exceeded when trying to connect');
      assert.equal(pool.totalCount, 2);
      assert.equal(pool.idleCount, 2);
    } finally {
      await pool.end();
    }
  });

  test('sqlserver: SET XACT_ABORT ON does not leak into the shared pool', { skip: skipUnless('sqlserver') }, async () => {
    await capture(sqlserver.demo);
    const pool = await sqlserver.connect();
    try {
      const { recordset } = await pool.request().query('SELECT CAST(@@OPTIONS & 16384 AS INT) AS xact_abort');
      assert.equal(recordset[0].xact_abort, 0);
    } finally {
      await pool.close();
    }
  });

  test('mongodb: operator injection is rejected', { skip: skipUnless('mongodb') }, async () => {
    assert.match(await capture(mongodb.demo), /rejected \(title must be a string, got object\)/);
  });

  test('redis: reset never flushes the shared server', { skip: skipUnless('redis') }, async () => {
    const client = await redis.connect();
    try {
      await client.set('t_connect_nodejs_guard', 'keep');
      await capture(redis.demo);
      assert.equal(await client.get('t_connect_nodejs_guard'), 'keep');
    } finally {
      await client.del('t_connect_nodejs_guard');
      await client.close();
    }
  });
});
