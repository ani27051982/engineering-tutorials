/**
 * A small real HTTP load run per strategy that promises right answers. It
 * checks correctness only, never speed.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad, replayAndCheck } from '../../scripts/http-load.js';
import { answerText, slowRun } from '../../src/oracle.js';
import { normaliseQuery } from '../../src/query.js';
import { shopTable } from '../../src/workload.js';

for (const strategy of ['ranges', 'groups', 'inplace']) {
  it(`${strategy}: 8 clients, 500 requests, every answer right at its snapshot`, async () => {
    const r = await httpLoad({ clients: 8, requests: 500, writeShare: 0.1, seed: 5, strategy });
    assert.deepEqual(r.problems, []);
    assert.equal(r.reads, 500);
    assert.ok(r.writes > 20);
    assert.ok(r.dbQueries < r.reads, `${r.dbQueries} queries for ${r.reads} reads`);
  });
}

it('the replay check does find a wrong answer', () => {
  const shop = { categories: 1, perCategory: 5 };
  const query = normaliseQuery({ category: 'shoes', limit: 5 });
  const text = answerText(slowRun(shopTable(shop).rows.values(), query));
  const writes = [{ lsn: 6, id: 1, product: null }];
  assert.deepEqual(replayAndCheck(writes, [{ query, lsn: 5, text }], shop), []);
  assert.equal(replayAndCheck(writes, [{ query, lsn: 6, text }], shop).length, 1);
});
