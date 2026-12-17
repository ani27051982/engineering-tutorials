// Regression: fixtures/regression/abstractfactory.json, plus named bugs.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import {
  InvalidLabelError,
  LoginDialog,
  UnknownThemeError,
  factoryFor,
  themes,
} from '../../creational/abstractfactory/widget-factory.js';

const fixture = loadFixture('abstractfactory');

/** Runs one independent op; expected failures become "error". */
function apply([kind, theme, ...args]) {
  try {
    const factory = factoryFor(theme);
    if (kind === 'factory') return factory.theme;
    if (kind === 'button') return factory.createButton(args[0]).render();
    if (kind === 'checkbox') return factory.createCheckbox(args[0], args[1]).render();
    if (kind === 'dialog') return new LoginDialog(factory).render();
  } catch (err) {
    if (err instanceof UnknownThemeError || err instanceof InvalidLabelError) return ERROR;
    throw err;
  }
  throw new Error(`unknown op ${kind}`);
}

test('abstractfactory: known themes match the fixture', () => {
  assert.deepEqual(themes(), fixture.themes);
});

for (const c of fixture.cases) {
  test(`abstractfactory: ${c.name}`, () => {
    assert.deepEqual(c.ops.map(apply), c.expected);
  });
}

test('bug: factory lookup fell back to a default theme, so typos got the light theme', () => {
  assert.throws(() => factoryFor('drak'), UnknownThemeError);
});

test('bug: a dialog built one widget with new LightButton(...), mixing themes in dark mode', () => {
  assert.ok(new LoginDialog(factoryFor('dark')).render().every((line) => line.startsWith('[Dark ')));
});
