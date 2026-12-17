/**
 * End-to-end tests for auth.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp, DEMO } from '../support/app';

describe('e2e: auth', () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
  });
  afterAll(() => app.close());

  it('POST /api/auth/login is 200 with a token and the user', async () => {
    const res = await http.post('/api/auth/login').send({ email: DEMO.email, password: DEMO.password }).expect(200);
    expect(res.body.user).toEqual({ email: DEMO.email, name: DEMO.name });
    expect(res.body.accessToken.split('.')).toHaveLength(3);
  });

  it('POST /api/auth/login with an invalid body is 400 with every failing message', async () => {
    await http
      .post('/api/auth/login')
      .send({})
      .expect(400, { statusCode: 400, message: ['Email is required', 'Password is required'], error: 'Bad Request' });
    await http
      .post('/api/auth/login')
      .send({ email: 'demo@', password: 'short' })
      .expect(400)
      .expect((res) => expect(res.body.message).toEqual(['Enter a valid email', 'Password must be at least 8 characters']));
  });

  it('POST /api/auth/login with wrong credentials is 401', () =>
    http
      .post('/api/auth/login')
      .send({ email: DEMO.email, password: 'Wrong-pass1' })
      .expect(401, { statusCode: 401, message: 'Invalid email or password', error: 'Unauthorized' }));

  it('GET /api/auth/me is 200 with a token, 401 without or with a bad one', async () => {
    const { body } = await http.post('/api/auth/login').send({ email: DEMO.email, password: DEMO.password });
    await http.get('/api/auth/me').set('Authorization', `Bearer ${body.accessToken}`).expect(200, { email: DEMO.email, name: DEMO.name });
    await http.get('/api/auth/me').expect(401);
    await http.get('/api/auth/me').set('Authorization', 'Bearer not.a.jwt').expect(401);
    await http.get('/api/auth/me').set('Authorization', `Basic ${body.accessToken}`).expect(401);
  });
});
