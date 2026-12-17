// Unit tests: creational/abstractfactory
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  Button,
  Checkbox,
  DarkThemeFactory,
  InvalidLabelError,
  LightButton,
  LightThemeFactory,
  LoginDialog,
  UnknownThemeError,
  WidgetFactory,
  factoryFor,
  themes,
} from '../../creational/abstractfactory/widget-factory.js';

test('the light factory makes only light products', () => {
  const factory = new LightThemeFactory();
  const button = factory.createButton('OK');
  const box = factory.createCheckbox('Remember me', true);
  assert.deepEqual([factory.theme, button.theme, box.theme], ['light', 'light', 'light']);
  assert.equal(button.render(), '[Light Button: OK]');
  assert.equal(box.render(), '[Light Checkbox: x Remember me]');
  assert.ok(button instanceof Button && box instanceof Checkbox);
});

test('the dark factory makes only dark products', () => {
  const factory = new DarkThemeFactory();
  assert.equal(factory.createButton('OK').render(), '[Dark Button: OK]');
  assert.equal(factory.createCheckbox('Subscribe').render(), '[Dark Checkbox: _ Subscribe]');
});

test('toggle flips the checkbox mark', () => {
  const box = new DarkThemeFactory().createCheckbox('Remember me', false);
  box.toggle();
  assert.equal(box.isChecked(), true);
  assert.equal(box.render(), '[Dark Checkbox: x Remember me]');
  box.toggle();
  assert.equal(box.isChecked(), false);
});

test('factoryFor trims and ignores case', () => {
  assert.ok(factoryFor('  Dark ') instanceof DarkThemeFactory);
  assert.ok(factoryFor('LIGHT') instanceof LightThemeFactory);
  assert.deepEqual(themes(), ['dark', 'light']);
});

test('factoryFor rejects unknown or blank themes', () => {
  for (const name of ['blue', '', '   ', undefined]) {
    assert.throws(() => factoryFor(name), UnknownThemeError);
  }
});

test('labels are kept verbatim but blank labels fail', () => {
  assert.equal(new LightButton(' Go ').label, ' Go ');
  assert.throws(() => new LightThemeFactory().createButton(''), InvalidLabelError);
  assert.throws(() => new DarkThemeFactory().createCheckbox('  ', true), InvalidLabelError);
});

test('the login dialog uses one family', () => {
  const dialog = new LoginDialog(factoryFor('dark'));
  dialog.toggleRemember();
  assert.equal(dialog.theme, 'dark');
  assert.deepEqual(dialog.render(), [
    '[Dark Checkbox: x Remember me]',
    '[Dark Button: Log in]',
    '[Dark Button: Cancel]',
  ]);
});

test('a new family needs no change in the client', () => {
  class ContrastButton extends Button {
    get theme() {
      return 'contrast';
    }
  }
  class ContrastCheckbox extends Checkbox {
    get theme() {
      return 'contrast';
    }
  }
  class ContrastFactory extends WidgetFactory {
    get theme() {
      return 'contrast';
    }
    createButton(label) {
      return new ContrastButton(label);
    }
    createCheckbox(label, checked = false) {
      return new ContrastCheckbox(label, checked);
    }
  }
  assert.deepEqual(new LoginDialog(new ContrastFactory()).render(), [
    '[Contrast Checkbox: _ Remember me]',
    '[Contrast Button: Log in]',
    '[Contrast Button: Cancel]',
  ]);
});
