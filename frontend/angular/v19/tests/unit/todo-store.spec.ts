/**
 * Unit tests for todo-store.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { TodoStore } from '../../src/app/todos/todo-store';

describe('TodoStore (signals, writable filter)', () => {
  let store: TodoStore;

  beforeEach(() => {
    store = TestBed.inject(TodoStore);
  });

  it('adds trimmed todos and derives the remaining label', () => {
    expect(store.add('  Buy milk ')).toBeNull();
    expect(store.add('Walk the dog')).toBeNull();
    expect(store.visible().map((t) => t.title)).toEqual(['Buy milk', 'Walk the dog']);
    expect(store.remainingLabel()).toBe('2 items left');
  });

  it('returns the validation message and adds nothing for a blank title', () => {
    expect(store.add('   ')).toBe('Title is required');
    expect(store.all()).toEqual([]);
  });

  it('toggles, filters and clears completed', () => {
    store.add('a');
    store.add('b');
    store.add('c');
    store.toggle(2);
    expect(store.remainingLabel()).toBe('2 items left');
    expect(store.hasCompleted()).toBe(true);

    store.filter.set('active');
    expect(store.filter()).toBe('active');
    expect(store.visible().map((t) => t.title)).toEqual(['a', 'c']);
    store.filter.set('completed');
    expect(store.visible().map((t) => t.title)).toEqual(['b']);

    store.clearCompleted();
    store.filter.set('all');
    expect(store.visible().map((t) => t.title)).toEqual(['a', 'c']);
    expect(store.hasCompleted()).toBe(false);
  });

  it('removes a todo and never reuses its id', () => {
    store.add('keep');
    store.add('drop');
    store.remove(2);
    store.add('new');
    expect(store.all().map((t) => [t.id, t.title])).toEqual([
      [1, 'keep'],
      [3, 'new'],
    ]);
    expect(store.remainingLabel()).toBe('2 items left');
  });

  it('computed values are cached until their inputs change', () => {
    store.add('a');
    const first = store.visible();
    expect(store.visible()).toBe(first);
    store.toggle(1);
    expect(store.visible()).not.toBe(first);
  });
});
