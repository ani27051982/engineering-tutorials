/**
 * Regression tests for todo-ids-never-reused.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { TodosService } from '../../src/todos/todos.service';
import { createApp } from '../support/app';

/**
 * Bug guarded: a deleted todo's id handed out again. Plain SQLite
 * `INTEGER PRIMARY KEY` reuses the highest id after a delete; only
 * AUTOINCREMENT (TypeORM's @PrimaryGeneratedColumn on SQLite) never does.
 * A reused id would let an old PATCH /api/todos/:id hit a brand-new todo.
 */
describe('regression: todo ids are never reused after a delete', () => {
  let app: INestApplication;
  beforeAll(async () => {
    app = await createApp();
  });
  afterAll(() => app.close());

  it('gives the next todo a fresh id', async () => {
    const todos = app.get(TodosService);
    const first = await todos.create('ids@example.com', 'first');
    const second = await todos.create('ids@example.com', 'second');
    await todos.remove('ids@example.com', second.id);
    const third = await todos.create('ids@example.com', 'third');
    expect(third.id).toBeGreaterThan(second.id);
    expect(third.id).not.toBe(first.id);
  });
});
