/**
 * Database end-to-end tests: the whole app over HTTP against a real
 * PostgreSQL, MySQL, Oracle or SQL Server server, chosen by DB_TYPE. Without
 * DB_TYPE (or with sqljs) every test here is skipped; the default suites
 * already cover sql.js.
 *
 * Run: make test-db DB=postgres   (or mysql, oracle, mssql)
 *
 * The tables live in this folder's own namespace and persist between runs, so
 * every test is written to be re-runnable: the seed is only inserted once, and
 * the rows a test adds belong to an owner unique to this run and are deleted
 * in afterAll.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { DataSource, In } from 'typeorm';
import { fromEnv, isRealDatabase, namespaceOf, resolveDbType } from '../../src/database/database-config';
import { runDemo } from '../../src/database/demo';
import { computeStats } from '../../src/logic/dashboard';
import { TodoEntity } from '../../src/todos/todo.entity';
import { TodosService } from '../../src/todos/todos.service';
import { createApp, demoData, tokenFor } from '../support/app';

const read = fromEnv();
const type = resolveDbType(read);
const describeDb = isRealDatabase(read) ? describe : describe.skip;
// A real server is slower than sql.js in memory: Oracle's catalogue queries in the
// schema-builder dry run alone can take several seconds on a CI runner.
jest.setTimeout(60_000);

/** One query per database that names where the tables actually are. */
const WHERE_AM_I: Record<string, string> = {
  postgres: `SELECT table_schema AS "ns" FROM information_schema.tables WHERE table_name = 'product' AND table_schema = '${namespaceOf(read)}'`,
  mysql: 'SELECT DATABASE() AS ns',
  mssql: 'SELECT DB_NAME() AS ns',
  oracle: 'SELECT USER AS "ns" FROM dual',
};

describeDb(`database e2e on ${type}`, () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;
  let auth: { Authorization: string };
  let ds: DataSource;
  // Unique per run, so a run never sees (or deletes) another run's todos.
  const run = `${Date.now().toString(36)}${Math.floor(Math.random() * 1e4)}`;
  const owner = `db-e2e-${run}@example.com`;
  const owners = [owner, `case-${run}@example.com`, `Case-${run}@example.com`];

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
    auth = { Authorization: `Bearer ${await tokenFor(app, owner)}` };
    ds = app.get(DataSource);
  });

  afterAll(async () => {
    if (ds?.isInitialized) await ds.getRepository(TodoEntity).delete({ owner: In(owners) });
    await app?.close();
  });

  it('is connected to the database DB_TYPE names, inside this tutorial’s namespace', async () => {
    expect(ds.options.type).toBe(type);
    const rows: { ns: string }[] = await ds.query(WHERE_AM_I[type]);
    expect(rows.map((r) => r.ns.toLowerCase())).toEqual([namespaceOf(read).toLowerCase()]);
  });

  it('the entity mapping is stable: synchronize finds nothing to change on the next start', async () => {
    // A column type the database reports back differently from the entity
    // (say 'integer' read back as 'number') makes TypeORM drop and re-add
    // that column, with its data, on every start. This catches it.
    const pending = await ds.driver.createSchemaBuilder().log();
    expect(pending.upQueries.map((q) => q.query)).toEqual([]);
  });

  it('seeds the catalogue once and serves it exactly like sql.js', async () => {
    const res = await http.get('/api/products').expect(200);
    expect(res.body).toHaveLength(12);
    expect(res.body[0]).toEqual({ id: 11, name: 'Building Blocks Set', category: 'toys', priceCents: 4999, stock: 1, rating: 49 });
    await http.get('/api/categories').expect(200, ['books', 'electronics', 'kitchen', 'toys']);
    await http.get('/api/products/7').expect(200).expect((r) => expect(r.body.name).toBe("Chef's Knife"));
  });

  it('GET /api/dashboard is computeStats over the orders table', () =>
    http.get('/api/dashboard').set(auth).expect(200, computeStats(demoData().orders)));

  it('GET /api/orders sorts newest first and filters by status and date in SQL', async () => {
    const all = await http.get('/api/orders').set(auth).expect(200);
    expect(all.body.map((o: { id: number }) => o.id)).toEqual([...demoData().orders].sort((x, y) => y.id - x.id).map((o) => o.id));
    const pending = await http.get('/api/orders?status=pending').set(auth).expect(200);
    expect(pending.body.map((o: { id: number }) => o.id)).toEqual([1012, 1006]);
    const recent = await http.get('/api/orders?from=2026-11-22').set(auth).expect(200);
    expect(recent.body.map((o: { id: number }) => o.id)).toEqual([1016, 1015, 1014]);
  });

  it('todos round-trip with numeric ids, real booleans and a database timestamp', async () => {
    const created = (await http.post('/api/todos').set(auth).send({ title: 'Learn TypeORM' }).expect(201)).body;
    expect(created).toEqual({ id: expect.any(Number), title: 'Learn TypeORM', done: false });
    await http.patch(`/api/todos/${created.id}`).set(auth).send({ done: true }).expect(200, { ...created, done: true });
    const list = await http.get('/api/todos').set(auth).expect(200);
    // `done` must be true, not 1 (MySQL TINYINT, Oracle NUMBER) or a Buffer.
    expect(list.body.todos).toEqual([{ ...created, done: true }]);

    const row = await ds.getRepository(TodoEntity).findOneByOrFail({ id: created.id });
    expect(row.createdAt).toBeInstanceOf(Date);
    // The column has no time zone; within 15 hours of now holds in every
    // zone the Node process might run in, and catches "1970" or "Invalid Date".
    expect(Math.abs(row.createdAt!.getTime() - Date.now())).toBeLessThan(15 * 3600 * 1000);
  });

  it('DELETE ?completed=true reports the row count the database deleted', async () => {
    await http.post('/api/todos').set(auth).send({ title: 'Open' }).expect(201);
    await http.delete('/api/todos?completed=true').set(auth).expect(200, { removed: 1 });
    const left = (await http.get('/api/todos').set(auth).expect(200)).body;
    expect(left.todos.map((t: { title: string }) => t.title)).toEqual(['Open']);
  });

  it('never reuses a deleted todo id (SERIAL, AUTO_INCREMENT, IDENTITY)', async () => {
    const a = (await http.post('/api/todos').set(auth).send({ title: 'Temporary' }).expect(201)).body;
    await http.delete(`/api/todos/${a.id}`).set(auth).expect(204);
    const b = (await http.post('/api/todos').set(auth).send({ title: 'Next' }).expect(201)).body;
    expect(b.id).toBeGreaterThan(a.id);
  });

  it('stores any language and emoji unchanged, up to 100 characters', async () => {
    // UTF-8 needs 3 bytes for a Devanagari letter and 4 for an emoji: a VARCHAR column in a
    // Latin code page would store "?", and a length that counts bytes would refuse the second title.
    for (const title of ['खरीदारी 買い物 😀', 'क'.repeat(100)]) {
      const created = (await http.post('/api/todos').set(auth).send({ title }).expect(201)).body;
      const row = await ds.getRepository(TodoEntity).findOneByOrFail({ id: created.id });
      expect(row.title).toBe(title);
    }
  });

  it('answers 404 for an id that does not fit the integer column', async () => {
    for (const id of ['2147483648', '-2147483649', '99999999999999999999']) {
      await http.get(`/api/products/${id}`).expect(404);
      await http.patch(`/api/todos/${id}`).set(auth).send({ done: true }).expect(404);
      await http.delete(`/api/todos/${id}`).set(auth).expect(404);
    }
  });

  it('compares text with the database’s collation: owners are case-insensitive on MySQL and SQL Server', async () => {
    const todos = app.get(TodosService);
    await todos.create(`Case-${run}@example.com`, 'Whose is this?');
    const seenByLowerCase = (await todos.list(`case-${run}@example.com`)).todos.length;
    // MySQL 8.4 (utf8mb4_0900_ai_ci) and SQL Server (SQL_Latin1_General_CP1_CI_AS)
    // default to case-insensitive comparisons; PostgreSQL and Oracle compare
    // bytes. Normalise emails (lower-case them) before they reach the database.
    const caseInsensitive = type === 'mysql' || type === 'mssql';
    expect(seenByLowerCase).toBe(caseInsensitive ? 1 : 0);
  });

  it('the runnable demo works here too: write, read, SUM, commit and rollback', async () => {
    const lines: string[] = [];
    const result = await runDemo(read, (line) => lines.push(line));
    expect(result.type).toBe(type);
    expect(result.productCount).toBe(12);
    expect(result.cheapest.map((p) => p.id)).toEqual([10, 12, 6]);
    expect(result.revenueByCategory).toEqual(computeStats(demoData().orders).revenueByCategory);
    // node-postgres and mysql2 return SUM() as a string; the others as a number.
    expect(result.sumType).toBe(type === 'postgres' || type === 'mysql' ? 'string' : 'number');
    expect(result.committedOrderFound).toBe(true);
    expect(result.rolledBackOrderFound).toBe(false);
    expect(lines).toContain('Same as the shared computeStats: yes');
  });
});
