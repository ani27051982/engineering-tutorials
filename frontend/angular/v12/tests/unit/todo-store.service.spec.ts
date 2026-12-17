/**
 * Unit tests for todo-store.service.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { TodosView, TodoStore } from '../../src/app/todos/todo-store.service';

describe('TodoStore', () => {
  let store: TodoStore;
  let view: TodosView;

  beforeEach(() => {
    store = TestBed.inject(TodoStore);
    store.view$.subscribe((v) => (view = v));
  });

  it('starts empty with every filter shown', () => {
    expect(view).toEqual({ visible: [], filter: 'all', remainingLabel: '0 items left', total: 0 });
  });

  it('adds trimmed todos and counts what is left', () => {
    store.add('  Buy milk ');
    store.add('Walk the dog');
    expect(view.visible.map((t) => t.title)).toEqual(['Buy milk', 'Walk the dog']);
    expect(view.remainingLabel).toBe('2 items left');
  });

  it('throws the validation message and keeps the state on a blank title', () => {
    store.add('keep');
    expect(() => store.add('   ')).toThrow('Title is required');
    expect(view.total).toBe(1);
  });

  it('toggles, filters, removes and clears completed', () => {
    store.add('a');
    store.add('b');
    store.add('c');
    store.toggle(2);
    store.setFilter('completed');
    expect(view.visible.map((t) => t.title)).toEqual(['b']);
    store.setFilter('active');
    expect(view.visible.map((t) => t.title)).toEqual(['a', 'c']);
    store.remove(1);
    store.clearCompleted();
    store.setFilter('all');
    expect(view.visible.map((t) => t.id)).toEqual([3]);
  });

  it('replaces the state instead of mutating it, so OnPush sees a new array', () => {
    store.add('a');
    const before = view.visible;
    store.toggle(1);
    expect(view.visible).not.toBe(before);
    expect(before[0].done).toBe(false);
  });
});
