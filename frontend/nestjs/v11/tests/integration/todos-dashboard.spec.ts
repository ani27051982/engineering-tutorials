/**
 * Integration tests for todos-dashboard.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { DashboardService } from '../../src/dashboard/dashboard.service';
import { computeStats } from '../../src/logic/dashboard';
import { TodosService } from '../../src/todos/todos.service';
import { createApp, demoData } from '../support/app';

/** The services against the real sql.js database. */
describe('todos and dashboard on the real database', () => {
  let app: INestApplication;
  let todos: TodosService;

  beforeAll(async () => {
    app = await createApp();
    todos = app.get(TodosService);
  });
  afterAll(() => app.close());

  it('keeps each user’s list separate', async () => {
    const mine = await todos.create('ana@example.com', 'Mine');
    await todos.create('bo@example.com', 'Theirs');
    expect((await todos.list('ana@example.com')).todos).toEqual([mine]);
    await expect(todos.update('bo@example.com', mine.id, { done: true })).rejects.toThrow(`No todo with id ${mine.id}`);
  });

  it('walks the whole todo flow: add, tick, filter, clear', async () => {
    const owner = 'flow@example.com';
    const a = await todos.create(owner, 'Learn modules');
    await todos.create(owner, 'Learn guards');
    await todos.update(owner, a.id, { done: true });
    expect((await todos.list(owner, 'active')).todos.map((t) => t.title)).toEqual(['Learn guards']);
    expect((await todos.list(owner)).label).toBe('1 item left');
    expect(await todos.clearCompleted(owner)).toEqual({ removed: 1 });
    expect((await todos.list(owner, 'completed')).todos).toEqual([]);
  });

  it('computes the dashboard from the seeded orders table', async () => {
    await expect(app.get(DashboardService).stats()).resolves.toEqual(computeStats(demoData().orders));
  });

  it('lists orders newest first and by status', async () => {
    const all = await app.get(DashboardService).list();
    expect(all[0].createdAt >= all[all.length - 1].createdAt).toBe(true);
    expect(all.map((o) => o.id)).toEqual([...demoData().orders].sort((x, y) => y.id - x.id).map((o) => o.id));
    const pending = await app.get(DashboardService).list({ status: 'pending' });
    expect(pending.map((o) => o.id)).toEqual([1012, 1006]);
  });
});
