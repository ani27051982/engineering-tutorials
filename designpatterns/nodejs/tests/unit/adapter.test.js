// Unit tests: structural/adapter
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  LegacyFahrenheitSensor,
  CelsiusSensor,
  FahrenheitToCelsiusAdapter,
  fahrenheitToCelsius,
  averageCelsius,
  isTemperatureSensor,
} from '../../structural/adapter/temperature-adapter.js';

const close = (actual, expected) => assert.ok(Math.abs(actual - expected) < 1e-9, `${actual} != ${expected}`);

test('conversion formula on known points', () => {
  close(fahrenheitToCelsius(32), 0);
  close(fahrenheitToCelsius(212), 100);
  close(fahrenheitToCelsius(-40), -40);
  close(fahrenheitToCelsius(98.6), 37);
});

test('adapter exposes the Celsius interface', () => {
  const adapter = new FahrenheitToCelsiusAdapter(new LegacyFahrenheitSensor('LEG-7', () => 212));
  assert.ok(isTemperatureSensor(adapter));
  close(adapter.readCelsius(), 100);
  assert.equal(adapter.id(), 'LEG-7');
});

test('adapter reads the adaptee on every call', () => {
  let f = 32;
  const adapter = new FahrenheitToCelsiusAdapter(new LegacyFahrenheitSensor('x', () => f));
  close(adapter.readCelsius(), 0);
  f = 50;
  close(adapter.readCelsius(), 10);
});

test('legacy sensor alone does not satisfy the interface', () => {
  assert.equal(isTemperatureSensor(new LegacyFahrenheitSensor('x', () => 0)), false);
  assert.equal(isTemperatureSensor(null), false);
});

test('client code mixes native and adapted sensors', () => {
  const sensors = [new CelsiusSensor('new-1', () => 20), new FahrenheitToCelsiusAdapter(new LegacyFahrenheitSensor('old-1', () => 86))];
  close(averageCelsius(sensors), 25);
});

test('client rejects empty lists and unadapted sensors', () => {
  assert.throws(() => averageCelsius([]), RangeError);
  assert.throws(() => averageCelsius([new LegacyFahrenheitSensor('x', () => 0)]), TypeError);
});
