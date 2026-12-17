/**
 * Abstract Factory pattern: create a whole *family* of related objects
 * through one interface.
 *
 * A UI kit has two themes. `WidgetFactory` is the abstract factory with one
 * creation method per product (`createButton`, `createCheckbox`);
 * `LightThemeFactory` and `DarkThemeFactory` each make only products of their
 * own theme. The client (`LoginDialog`) receives one factory and builds every
 * widget through it, so it can never put a light button next to a dark
 * checkbox: the family stays consistent by construction.
 *
 * Renderings are plain text and match `fixtures/regression/abstractfactory.json`:
 * `[Light Button: OK]`, `[Dark Checkbox: x Remember me]` (`x` ticked, `_` not).
 *
 * @module creational/abstractfactory/widget-factory
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown by {@link factoryFor} for an unknown or blank theme name. */
export class UnknownThemeError extends Error {
  /** @param {string} theme the name that was asked for */
  constructor(theme) {
    super(`unknown theme "${theme}"; known: ${themes().join(', ')}`);
    this.name = 'UnknownThemeError';
    this.theme = theme;
  }
}

/** Thrown when a widget label is empty or only whitespace. */
export class InvalidLabelError extends Error {
  /** @param {unknown} label the rejected label */
  constructor(label) {
    super(`a widget label must not be blank, got ${JSON.stringify(label)}`);
    this.name = 'InvalidLabelError';
  }
}

/**
 * Validates a label. Labels are kept verbatim (not trimmed): what the caller
 * passed is what the user sees; only an invisible label is refused.
 * @param {unknown} label
 * @returns {string}
 */
function requireLabel(label) {
  if (typeof label !== 'string' || label.trim() === '') {
    throw new InvalidLabelError(label);
  }
  return label;
}

/**
 * Abstract product A: a button. Concrete families only choose their theme.
 * @abstract
 */
export class Button {
  #label;

  /** @param {string} label non-blank text, kept verbatim */
  constructor(label) {
    this.#label = requireLabel(label);
  }

  /** @returns {string} "light" or "dark" */
  get theme() {
    throw new Error('subclasses must implement theme');
  }

  /** @returns {string} the label as given */
  get label() {
    return this.#label;
  }

  /** @returns {string} e.g. "[Light Button: OK]" */
  render() {
    return `[${titleCase(this.theme)} Button: ${this.#label}]`;
  }
}

/**
 * Abstract product B: a checkbox with a checked state.
 * @abstract
 */
export class Checkbox {
  #label;
  #checked;

  /**
   * @param {string} label non-blank text, kept verbatim
   * @param {boolean} [checked=false] whether it starts ticked
   */
  constructor(label, checked = false) {
    this.#label = requireLabel(label);
    this.#checked = Boolean(checked);
  }

  /** @returns {string} "light" or "dark" */
  get theme() {
    throw new Error('subclasses must implement theme');
  }

  /** @returns {string} the label as given */
  get label() {
    return this.#label;
  }

  /** @returns {boolean} whether the box is ticked */
  isChecked() {
    return this.#checked;
  }

  /** Ticks an unticked box, unticks a ticked one. */
  toggle() {
    this.#checked = !this.#checked;
  }

  /** @returns {string} e.g. "[Dark Checkbox: x Remember me]" */
  render() {
    return `[${titleCase(this.theme)} Checkbox: ${this.#checked ? 'x' : '_'} ${this.#label}]`;
  }
}

/** Concrete product: a light button. */
export class LightButton extends Button {
  /** @returns {string} always "light" */
  get theme() {
    return 'light';
  }
}

/** Concrete product: a light checkbox. */
export class LightCheckbox extends Checkbox {
  /** @returns {string} always "light" */
  get theme() {
    return 'light';
  }
}

/** Concrete product: a dark button. */
export class DarkButton extends Button {
  /** @returns {string} always "dark" */
  get theme() {
    return 'dark';
  }
}

/** Concrete product: a dark checkbox. */
export class DarkCheckbox extends Checkbox {
  /** @returns {string} always "dark" */
  get theme() {
    return 'dark';
  }
}

/**
 * The abstract factory: one creation method per product of the family.
 * @abstract
 */
export class WidgetFactory {
  /** @returns {string} theme of every product this factory makes */
  get theme() {
    throw new Error('subclasses must implement theme');
  }

  /**
   * @param {string} label
   * @returns {Button}
   */
  createButton(label) {
    throw new Error(`createButton(${label}) not implemented`);
  }

  /**
   * @param {string} label
   * @param {boolean} [checked=false]
   * @returns {Checkbox}
   */
  createCheckbox(label, checked = false) {
    throw new Error(`createCheckbox(${label}, ${checked}) not implemented`);
  }
}

/** Concrete factory: makes only light widgets. */
export class LightThemeFactory extends WidgetFactory {
  /** @returns {string} "light" */
  get theme() {
    return 'light';
  }

  /**
   * @param {string} label
   * @returns {Button} a {@link LightButton}
   */
  createButton(label) {
    return new LightButton(label);
  }

  /**
   * @param {string} label
   * @param {boolean} [checked=false]
   * @returns {Checkbox} a {@link LightCheckbox}
   */
  createCheckbox(label, checked = false) {
    return new LightCheckbox(label, checked);
  }
}

/** Concrete factory: makes only dark widgets. */
export class DarkThemeFactory extends WidgetFactory {
  /** @returns {string} "dark" */
  get theme() {
    return 'dark';
  }

  /**
   * @param {string} label
   * @returns {Button} a {@link DarkButton}
   */
  createButton(label) {
    return new DarkButton(label);
  }

  /**
   * @param {string} label
   * @param {boolean} [checked=false]
   * @returns {Checkbox} a {@link DarkCheckbox}
   */
  createCheckbox(label, checked = false) {
    return new DarkCheckbox(label, checked);
  }
}

/** Theme name -> factory class; a fresh factory per lookup keeps callers independent. */
const FACTORIES = new Map([
  ['light', LightThemeFactory],
  ['dark', DarkThemeFactory],
]);

/** @returns {string[]} the known theme names, sorted: ["dark", "light"] */
export function themes() {
  return [...FACTORIES.keys()].sort();
}

/**
 * Returns the factory for a theme name (trimmed, case-insensitive). This is
 * the only place where a name becomes a concrete factory, and it never falls
 * back to a default: a typo in the configuration must be loud.
 * @param {string} theme e.g. "dark" or " Light "
 * @returns {WidgetFactory}
 * @throws {UnknownThemeError} for an unknown, empty or whitespace-only name
 */
export function factoryFor(theme) {
  const Factory = typeof theme === 'string' ? FACTORIES.get(theme.trim().toLowerCase()) : undefined;
  if (!Factory) {
    throw new UnknownThemeError(theme);
  }
  return new Factory();
}

/**
 * The client: a login form built entirely through the factory it is given.
 * It knows only the abstract types, so switching the theme is a different
 * factory, never a change here.
 */
export class LoginDialog {
  #factory;
  #remember;
  #buttons;

  /** @param {WidgetFactory} factory the family to use */
  constructor(factory) {
    this.#factory = factory;
    this.#remember = factory.createCheckbox('Remember me', false);
    this.#buttons = [factory.createButton('Log in'), factory.createButton('Cancel')];
  }

  /** @returns {string} theme of the factory the dialog was built with */
  get theme() {
    return this.#factory.theme;
  }

  /** Ticks or unticks the "Remember me" checkbox. */
  toggleRemember() {
    this.#remember.toggle();
  }

  /** @returns {string[]} the checkbox, then "Log in", then "Cancel" */
  render() {
    return [this.#remember.render(), ...this.#buttons.map((b) => b.render())];
  }
}

/**
 * @param {string} word
 * @returns {string} the word with a capital first letter
 */
function titleCase(word) {
  return word.charAt(0).toUpperCase() + word.slice(1);
}

/**
 * Runnable demo: renders the same `LoginDialog` with the light and the dark
 * factory, so the client code stays identical while the whole widget family
 * changes. Also shows the theme lookup (case and spaces ignored), toggling a
 * checkbox and the two errors (unknown theme, blank label).
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node creational/abstractfactory/widget-factory.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Abstract Factory: themed widgets ==');
  console.log(`themes() -> [${themes().join(', ')}]`);
  // LoginDialog only knows WidgetFactory; the family is chosen once, here.
  for (const theme of themes()) {
    const dialog = new LoginDialog(factoryFor(theme));
    console.log(`LoginDialog(${theme}).render() -> ${dialog.render().join(' ')}`);
  }
  const dialog = new LoginDialog(factoryFor('dark'));
  dialog.toggleRemember();
  console.log(`dark dialog after toggleRemember() -> ${dialog.render()[0]}`);
  console.log(`factoryFor('  Light ').createButton('OK').render() -> ${factoryFor('  Light ').createButton('OK').render()}`);
  const box = factoryFor('light').createCheckbox('Newsletter', true);
  console.log(`light checkbox checked=true -> ${box.render()} (isChecked ${box.isChecked()})`);
  try {
    factoryFor('neon');
  } catch (err) {
    console.log(`factoryFor('neon') -> error: ${err.name}: ${err.message}`);
  }
  try {
    factoryFor('dark').createButton('   ');
  } catch (err) {
    console.log(`createButton('   ') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
