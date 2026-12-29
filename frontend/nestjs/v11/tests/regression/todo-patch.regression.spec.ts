/**
 * Regression tests for todo-patch.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { getRepositoryToken } from '@nestjs/typeorm';
import request from 'supertest';
import { Repository } from 'typeorm';
import { TodoEntity } from '../../src/todos/todo.entity';
import { TodosService } from '../../src/todos/todos.service';
import { createApp, tokenFor } from '../support/app';

/**
 * Bugs guarded, all in `PATCH /api/todos/:id`:
 *
 * - `@IsOptional()` lets `null` through as well as "missing". `{"done": null}`
 *   then reached the NOT NULL column (500) and `{"title": null}` reached
 *   `title.trim()`, whose TypeError text was sent to the client.
 * - reading the row, changing it in memory and calling `save()` inserted the
 *   todo again when it was deleted in between, because `save()` inserts what it
 *   does not find.
 */
describe('regression: PATCH /api/todos/:id', () => {
  const owner = 'patch@example.com';
  let app: INestApplication;
  let auth: { Authorization: string };

  beforeAll(async () => {
    app = await createApp();
    auth = { Authorization: `Bearer ${await tokenFor(app, owner)}` };
  });
  afterEach(() => jest.restoreAllMocks());
  afterAll(() => app.close());

  it('answers 400 for null, and changes nothing', async () => {
    const http = request(app.getHttpServer());
    const todo = (await http.post('/api/todos').set(auth).send({ title: 'Keep me' }).expect(201)).body;
    await http
      .patch(`/api/todos/${todo.id}`)
      .set(auth)
      .send({ done: null })
      .expect(400, { message: ['done must be a boolean value'], error: 'Bad Request', statusCode: 400 });
    await http
      .patch(`/api/todos/${todo.id}`)
      .set(auth)
      .send({ title: null })
      .expect(400, { message: ['title must be a string'], error: 'Bad Request', statusCode: 400 });
    expect((await app.get(TodosService).list(owner)).todos).toEqual([todo]);
  });

  it('does not bring back a todo that is deleted while it is being renamed', async () => {
    const todos = app.get(TodosService);
    const repo = app.get<Repository<TodoEntity>>(getRepositoryToken(TodoEntity));
    const { id } = await todos.create(owner, 'Going away');
    const read = repo.findOneBy.bind(repo);
    // The other request's DELETE lands right after this request has read the row.
    jest.spyOn(repo, 'findOneBy').mockImplementationOnce(async (where) => {
      const row = await read(where);
      await repo.delete({ id });
      return row;
    });
    await todos.update(owner, id, { title: 'Renamed' }).catch(() => undefined);
    expect(await repo.countBy({ id })).toBe(0);
  });
});
