// Unit tests: creational/builder
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  HttpRequestBuilder,
  RequestValidationError,
  DEFAULT_TIMEOUT_MS,
} from '../../creational/builder/http-request-builder.js';

const URL = 'https://api.example.com/orders';

test('defaults: GET, no body, default timeout', () => {
  const req = new HttpRequestBuilder().url(URL).build();
  assert.equal(req.method, 'GET');
  assert.equal(req.body, null);
  assert.equal(req.timeoutMs, DEFAULT_TIMEOUT_MS);
  assert.deepEqual(req.headers, {});
});

test('all parts are set through the fluent API', () => {
  const req = new HttpRequestBuilder()
    .method('post')
    .url(URL)
    .header('Content-Type', 'application/json')
    .query('page', 2)
    .query('tag', 'a b')
    .body('{}')
    .timeout(5000)
    .build();
  assert.equal(req.method, 'POST');
  assert.deepEqual(req.headers, { 'content-type': 'application/json' });
  assert.equal(req.fullUrl(), `${URL}?page=2&tag=a+b`);
  assert.equal(req.body, '{}');
  assert.equal(req.timeoutMs, 5000);
});

test('missing url is an error', () => {
  assert.throws(() => new HttpRequestBuilder().build(), RequestValidationError);
});

test('body on GET is an error', () => {
  assert.throws(() => new HttpRequestBuilder().url(URL).body('x').build(), /must not have a body/);
});

test('invalid url, method and timeout are errors', () => {
  assert.throws(() => new HttpRequestBuilder().url('not a url').build(), RequestValidationError);
  assert.throws(() => new HttpRequestBuilder().url('ftp://x.example').build(), RequestValidationError);
  assert.throws(() => new HttpRequestBuilder().url(URL).method('BREW').build(), RequestValidationError);
  assert.throws(() => new HttpRequestBuilder().url(URL).timeout(0).build(), RequestValidationError);
  assert.throws(() => new HttpRequestBuilder().url(URL).timeout(1.5).build(), RequestValidationError);
});

test('built request is immutable', () => {
  const req = new HttpRequestBuilder().url(URL).header('a', '1').build();
  assert.throws(() => {
    req.method = 'DELETE';
  }, TypeError);
  assert.throws(() => {
    req.headers.b = '2';
  }, TypeError);
});

test('fullUrl puts the query before a fragment', () => {
  const req = new HttpRequestBuilder().url(`${URL}#top?x`).query('y', 2).build();
  assert.equal(req.fullUrl(), `${URL}?y=2#top?x`);
});

test('fullUrl appends to an existing query string', () => {
  const req = new HttpRequestBuilder().url(`${URL}?x=1`).query('y', 2).build();
  assert.equal(req.fullUrl(), `${URL}?x=1&y=2`);
});
