// Integration: Composite + Abstract Factory + Observer.
//
// A file tree is shown as widgets made by one theme factory: an "Open"
// button and one checkbox per text file. A "theme.changed" event on the
// EventBus swaps the factory; no widget of the old theme survives.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventBus } from '../../behavioral/observer/event-bus.js';
import { UnknownThemeError, factoryFor } from '../../creational/abstractfactory/widget-factory.js';
import { Directory, File } from '../../structural/composite/file-system.js';

class FileBrowser {
  name = 'browser';
  selected = new Set();

  constructor(root, factory) {
    this.root = root;
    this.factory = factory;
  }

  /** Observer callback: switch the whole family at once. */
  update(_topic, theme) {
    this.factory = factoryFor(theme);
  }

  render() {
    const header = this.factory.createButton(`Open (${this.root.fileCount()} files, ${this.root.size()} B)`);
    const boxes = this.root
      .findByExtension('txt')
      .map((path) => this.factory.createCheckbox(path, this.selected.has(path)));
    return [header, ...boxes].map((widget) => widget.render());
  }
}

function buildTree() {
  const root = new Directory('home');
  const notes = new Directory('notes');
  notes.add(new File('todo.txt', 12));
  notes.add(new File('ideas.md', 30));
  root.add(notes);
  root.add(new File('plan.txt', 8));
  return root;
}

test('the browser follows theme events', () => {
  const bus = new EventBus();
  const browser = new FileBrowser(buildTree(), factoryFor('light'));
  browser.selected.add('home/plan.txt');
  bus.subscribe(browser, 'theme.changed');

  assert.deepEqual(browser.render(), [
    '[Light Button: Open (3 files, 50 B)]',
    '[Light Checkbox: _ home/notes/todo.txt]',
    '[Light Checkbox: x home/plan.txt]',
  ]);
  bus.publish('theme.changed', 'Dark');
  const lines = browser.render();
  assert.ok(lines.every((line) => line.startsWith('[Dark ')));
  assert.equal(lines[2], '[Dark Checkbox: x home/plan.txt]');
});

test('an unknown theme event reaches the publisher and keeps the old theme', () => {
  const bus = new EventBus();
  const browser = new FileBrowser(buildTree(), factoryFor('dark'));
  bus.subscribe(browser, 'theme.changed');
  assert.throws(
    () => bus.publish('theme.changed', 'neon'),
    (err) => err instanceof AggregateError && err.errors[0] instanceof UnknownThemeError,
  );
  assert.ok(browser.render()[0].startsWith('[Dark Button'));
});
