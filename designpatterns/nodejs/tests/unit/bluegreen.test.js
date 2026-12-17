// Unit tests: microservices/bluegreen
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { BLUE, BlueGreenDeployment, DeploymentError, GREEN } from '../../microservices/bluegreen/blue-green.js';

const version = (name, healthStatus = 200) => ({ path }) =>
  path === '/health' ? { status: healthStatus, body: 'health' } : { status: 200, body: name };
const body = async (bg, path = '/') => (await bg.handle({ method: 'GET', path })).body;

test('initial state: blue live with v1, green empty', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  assert.deepEqual([bg.live(), bg.idle(), bg.versionOf(BLUE), bg.versionOf(GREEN)], [BLUE, GREEN, 'v1', '']);
  assert.equal(bg.isSwitching(), false);
  assert.equal(await body(bg), 'v1');
});

test('a deploy is invisible until the switch', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  assert.equal(bg.deploy('v2', version('v2')), GREEN);
  assert.equal(await body(bg), 'v1');
  assert.equal(await bg.switchOver(), GREEN);
  assert.equal(await body(bg), 'v2');
  assert.equal(bg.deploy('v3', version('v3')), BLUE, 'the next deploy goes to the other side');
});

test('rollback is instant and toggles', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  bg.deploy('v2', version('v2'));
  await bg.switchOver();
  assert.equal(bg.rollback(), BLUE);
  assert.equal(await body(bg), 'v1');
  assert.equal(bg.rollback(), GREEN);
  assert.equal(await body(bg), 'v2');
});

test('an unhealthy or empty idle environment is refused', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  await assert.rejects(bg.switchOver(), /nothing deployed/);
  bg.deploy('v2', version('v2', 503));
  await assert.rejects(bg.switchOver(), /failed its health check/);
  assert.equal(bg.live(), BLUE);
});

test('a crashing or rejecting health check counts as unhealthy', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  bg.deploy('v2', () => {
    throw new Error('not started');
  });
  await assert.rejects(bg.beginSwitch(), DeploymentError);
  bg.deploy('v2.1', async () => {
    throw new Error('still not started');
  });
  await assert.rejects(bg.beginSwitch(), DeploymentError);
  assert.equal(bg.isSwitching(), false);
});

test('custom health path', async () => {
  const paths = [];
  const bg = new BlueGreenDeployment('v1', version('v1'), { healthPath: '/ready' });
  bg.deploy('v2', ({ path }) => (paths.push(path), { status: path === '/ready' ? 200 : 404, body: '' }));
  assert.equal(await bg.switchOver(), GREEN);
  assert.deepEqual(paths, ['/ready']);
});

test('switch-in-progress guards', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  bg.deploy('v2', version('v2'));
  assert.equal(await bg.beginSwitch(), GREEN);
  assert.equal(bg.isSwitching(), true);
  assert.equal(await body(bg), 'v1', 'traffic stays on the old side while switching');
  assert.throws(() => bg.deploy('v3', version('v3')), /switch is in progress/);
  await assert.rejects(bg.beginSwitch(), /already in progress/);
  assert.throws(() => bg.rollback(), DeploymentError);
  assert.equal(bg.completeSwitch(), GREEN);
  assert.throws(() => bg.completeSwitch(), /no switch in progress/);
});

test('abort keeps the old version live', async () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  assert.throws(() => bg.abortSwitch(), DeploymentError);
  bg.deploy('v2', version('v2'));
  await bg.beginSwitch();
  bg.abortSwitch();
  assert.deepEqual([bg.isSwitching(), bg.live(), await body(bg)], [false, BLUE, 'v1']);
});

test('unknown environment name and nothing to roll back to', () => {
  const bg = new BlueGreenDeployment('v1', version('v1'));
  assert.throws(() => bg.versionOf('purple'), DeploymentError);
  assert.throws(() => bg.rollback(), /nothing to roll back to/);
});
