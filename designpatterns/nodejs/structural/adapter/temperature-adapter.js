/**
 * Adapter pattern: make a legacy Fahrenheit sensor usable where the code
 * expects a Celsius `TemperatureSensor`.
 *
 * The adapter *wraps* the legacy object (composition) and translates calls:
 * the client keeps one interface, and the legacy class stays untouched.
 *
 * JavaScript has no `interface` keyword. The contract is documented with a
 * JSDoc typedef and checked at run time by {@link isTemperatureSensor}
 * ("duck typing").
 *
 * @module structural/adapter/temperature-adapter
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The interface the application depends on.
 * @typedef {object} TemperatureSensor
 * @property {() => number} readCelsius current temperature in degrees Celsius
 * @property {() => string} id sensor identifier
 */

/**
 * Third-party / legacy class we cannot change. It only speaks Fahrenheit and
 * uses its own method names.
 */
export class LegacyFahrenheitSensor {
  /**
   * @param {string} serial device serial number
   * @param {() => number} readHardware returns the raw Fahrenheit reading
   */
  constructor(serial, readHardware) {
    this.serial = serial;
    this.readHardware = readHardware;
  }

  /** @returns {number} temperature in degrees Fahrenheit */
  getTemperatureFahrenheit() {
    return this.readHardware();
  }
}

/** A modern sensor that already implements {@link TemperatureSensor}. */
export class CelsiusSensor {
  /**
   * @param {string} sensorId
   * @param {() => number} readHardware returns degrees Celsius
   */
  constructor(sensorId, readHardware) {
    this.sensorId = sensorId;
    this.readHardware = readHardware;
  }

  /** @returns {number} */
  readCelsius() {
    return this.readHardware();
  }

  /** @returns {string} */
  id() {
    return this.sensorId;
  }
}

/**
 * Converts Fahrenheit to Celsius. Pure function, exported for testing.
 * @param {number} fahrenheit
 * @returns {number} (F - 32) * 5 / 9
 */
export function fahrenheitToCelsius(fahrenheit) {
  return ((fahrenheit - 32) * 5) / 9;
}

/** Adapts a {@link LegacyFahrenheitSensor} to the {@link TemperatureSensor} interface. */
export class FahrenheitToCelsiusAdapter {
  /** @type {LegacyFahrenheitSensor} */
  #legacy;

  /** @param {LegacyFahrenheitSensor} legacy the adaptee */
  constructor(legacy) {
    this.#legacy = legacy;
  }

  /** @returns {number} the legacy reading converted to Celsius */
  readCelsius() {
    return fahrenheitToCelsius(this.#legacy.getTemperatureFahrenheit());
  }

  /** @returns {string} the legacy serial, exposed under the new name */
  id() {
    return this.#legacy.serial;
  }
}

/**
 * Run-time check that an object satisfies {@link TemperatureSensor}.
 * @param {unknown} candidate
 * @returns {boolean}
 */
export function isTemperatureSensor(candidate) {
  return (
    candidate !== null &&
    typeof candidate === 'object' &&
    typeof candidate.readCelsius === 'function' &&
    typeof candidate.id === 'function'
  );
}

/**
 * Client code: knows only the interface, so it works with native and adapted
 * sensors alike.
 * @param {TemperatureSensor[]} sensors at least one sensor
 * @returns {number} mean temperature in Celsius
 * @throws {RangeError} when the list is empty
 * @throws {TypeError} when an element is not a TemperatureSensor
 */
export function averageCelsius(sensors) {
  if (sensors.length === 0) {
    throw new RangeError('need at least one sensor');
  }
  let total = 0;
  for (const sensor of sensors) {
    if (!isTemperatureSensor(sensor)) {
      throw new TypeError('not a TemperatureSensor (did you forget the adapter?)');
    }
    total += sensor.readCelsius();
  }
  return total / sensors.length;
}

/**
 * Runnable demo: a legacy sensor that only speaks Fahrenheit is wrapped in
 * `FahrenheitToCelsiusAdapter`, so it can be averaged together with a native
 * Celsius sensor. The hardware reads are fixed functions, so the output is
 * always the same. Also shows the two errors `averageCelsius` raises.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node structural/adapter/temperature-adapter.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Adapter: Fahrenheit sensor behind a Celsius interface ==');
  const legacy = new LegacyFahrenheitSensor('LEG-7', () => 212);
  const modern = new CelsiusSensor('CEL-1', () => 20);
  console.log(`legacy.getTemperatureFahrenheit() -> ${legacy.getTemperatureFahrenheit()} F`);
  // The legacy object lacks readCelsius()/id(), so the client rejects it as is.
  console.log(`isTemperatureSensor(legacy) -> ${isTemperatureSensor(legacy)}`);
  const adapted = new FahrenheitToCelsiusAdapter(legacy);
  console.log(`isTemperatureSensor(adapter) -> ${isTemperatureSensor(adapted)}`);
  console.log(`adapter.id() -> ${adapted.id()}, adapter.readCelsius() -> ${adapted.readCelsius()} C`);
  console.log(`fahrenheitToCelsius(-40) -> ${fahrenheitToCelsius(-40)} (the scales meet)`);
  console.log(`averageCelsius([CEL-1 20 C, LEG-7 212 F]) -> ${averageCelsius([modern, adapted])} C`);
  try {
    averageCelsius([modern, legacy]);
  } catch (err) {
    console.log(`averageCelsius([CEL-1, raw legacy]) -> error: ${err.name}: ${err.message}`);
  }
  try {
    averageCelsius([]);
  } catch (err) {
    console.log(`averageCelsius([]) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
