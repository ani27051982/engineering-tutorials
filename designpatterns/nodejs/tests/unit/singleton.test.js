// Unit tests: creational/singleton
//
// Author: Animesh Kumar Dubey
import { test, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { AppConfig } from '../../creational/singleton/app-config.js';

beforeEach(() => AppConfig.resetForTesting());

test('getInstance always returns the same object', () => {
  assert.equal(AppConfig.getInstance(), AppConfig.getInstance());
});

test('instance is created lazily, on first access only', () => {
  const before = AppConfig.instancesCreated;
  AppConfig.getInstance();
  AppConfig.getInstance();
  assert.equal(AppConfig.instancesCreated, before + 1);
});

test('direct construction is refused', () => {
  assert.throws(() => new AppConfig(), TypeError);
});

test('state is shared between holders', () => {
  const a = AppConfig.getInstance();
  a.set('logLevel', 'debug');
  assert.equal(AppConfig.getInstance().get('logLevel'), 'debug');
});

test('resetForTesting gives a fresh instance with defaults', () => {
  const first = AppConfig.getInstance();
  first.set('logLevel', 'debug');
  AppConfig.resetForTesting();
  const second = AppConfig.getInstance();
  assert.notEqual(first, second);
  assert.equal(second.get('logLevel'), 'info');
});

test('unknown key and empty key fail loudly', () => {
  const config = AppConfig.getInstance();
  assert.throws(() => config.get('nope'), RangeError);
  assert.throws(() => config.set('', 1), TypeError);
  assert.equal(config.has('appName'), true);
});

test('toJSON is a copy', () => {
  const config = AppConfig.getInstance();
  const copy = config.toJSON();
  copy.appName = 'changed';
  assert.equal(config.get('appName'), 'tutorials');
});
