/**
 * End-to-end tests for todos.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp, DEMO, tokenFor } from '../support/app';

describe('e2e: todos (signed in)', () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;
  let auth: { Authorization: string };
  let otherUser: { Authorization: string };

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
    const { body } = await http.post('/api/auth/login').send({ email: DEMO.email, password: DEMO.password });
    auth = { Authorization: `Bearer ${body.accessToken}` };
    otherUser = { Authorization: `Bearer ${await tokenFor(app, 'other@example.com')}` };
  });
  afterAll(() => app.close());

  it('every todo route is 401 without a token', async () => {
    await http.get('/api/todos').expect(401);
    await http.post('/api/todos').send({ title: 'x' }).expect(401);
    await http.patch('/api/todos/1').send({ done: true }).expect(401);
    await http.delete('/api/todos/1').expect(401);
    await http.delete('/api/todos?completed=true').expect(401);
  });

  it('GET /api/todos starts empty', () =>
    http.get('/api/todos').set(auth).expect(200, { todos: [], remaining: 0, label: '0 items left' }));

  it('POST /api/todos is 201, or 400 with the validateTitle message', async () => {
    const res = await http.post('/api/todos').set(auth).send({ title: '  Learn Nest  ' }).expect(201);
    expect(res.body).toEqual({ id: expect.any(Number), title: 'Learn Nest', done: false });
    await http.post('/api/todos').set(auth).send({ title: '   ' }).expect(400, { statusCode: 400, message: 'Title is required', error: 'Bad Request' });
    await http.post('/api/todos').set(auth).send({}).expect(400).expect((r) => expect(r.body.message).toBe('Title is required'));
    await http
      .post('/api/todos')
      .set(auth)
      .send({ title: 'x'.repeat(101) })
      .expect(400)
      .expect((r) => expect(r.body.message).toBe('Title must be 100 characters or fewer'));
  });

  it('GET /api/todos filters, counts, and rejects an unknown filter', async () => {
    const a = (await http.post('/api/todos').set(auth).send({ title: 'Active one' })).body;
    const b = (await http.post('/api/todos').set(auth).send({ title: 'Done one' })).body;
    await http.patch(`/api/todos/${b.id}`).set(auth).send({ done: true }).expect(200);
    const active = await http.get('/api/todos?filter=active').set(auth).expect(200);
    expect(active.body.todos.map((t: { id: number }) => t.id)).toContain(a.id);
    expect(active.body.todos.map((t: { id: number }) => t.id)).not.toContain(b.id);
    const completed = await http.get('/api/todos').query({ filter: 'completed' }).set(auth).expect(200);
    expect(completed.body.todos).toEqual([{ id: b.id, title: 'Done one', done: true }]);
    expect(completed.body.label).toBe(`${completed.body.remaining} items left`);
    await http.get('/api/todos?filter=urgent').set(auth).expect(400, { statusCode: 400, message: 'Unknown filter urgent', error: 'Bad Request' });
  });

  it('PATCH /api/todos/:id is 200, 400 for a bad title, 404 when not yours', async () => {
    const todo = (await http.post('/api/todos').set(auth).send({ title: 'Rename me' })).body;
    await http.patch(`/api/todos/${todo.id}`).set(auth).send({ title: 'Renamed', done: true }).expect(200, { id: todo.id, title: 'Renamed', done: true });
    await http.patch(`/api/todos/${todo.id}`).set(auth).send({ title: '' }).expect(400).expect((r) => expect(r.body.message).toBe('Title is required'));
    await http.patch(`/api/todos/${todo.id}`).set(otherUser).send({ done: false }).expect(404);
    await http.patch('/api/todos/99999').set(auth).send({ done: false }).expect(404, { statusCode: 404, message: 'No todo with id 99999', error: 'Not Found' });
  });

  it('DELETE /api/todos/:id is 204, then 404; another user gets 404', async () => {
    const todo = (await http.post('/api/todos').set(auth).send({ title: 'Delete me' })).body;
    await http.delete(`/api/todos/${todo.id}`).set(otherUser).expect(404);
    await http.delete(`/api/todos/${todo.id}`).set(auth).expect(204).expect((r) => expect(r.text).toBe(''));
    await http.delete(`/api/todos/${todo.id}`).set(auth).expect(404);
  });

  it('DELETE /api/todos?completed=true is 200 with the count', async () => {
    const before = (await http.get('/api/todos?filter=completed').set(auth)).body.todos.length;
    expect(before).toBeGreaterThan(0);
    await http.delete('/api/todos?completed=true').set(auth).expect(200, { removed: before });
    await http.delete('/api/todos').query({ completed: 'true' }).set(auth).expect(200, { removed: 0 });
    await http.delete('/api/todos').set(auth).expect(400);
  });

  it('each user sees only their own list', async () => {
    await http.post('/api/todos').set(otherUser).send({ title: 'Private' }).expect(201);
    const mine = await http.get('/api/todos').set(auth);
    expect(mine.body.todos.map((t: { title: string }) => t.title)).not.toContain('Private');
    const theirs = await http.get('/api/todos').set(otherUser);
    expect(theirs.body.todos.map((t: { title: string }) => t.title)).toEqual(['Private']);
  });
});
