/**
 * Unit tests for todoReducer.
 *
 * @author Animesh Kumar Dubey
 */
import { initialTodoState, todoReducer } from '../../src/todos/todoReducer';

describe('todoReducer', () => {
  it('adds, toggles, removes and clears through the shared logic', () => {
    let state = todoReducer(initialTodoState(), { type: 'add', title: 'a' });
    state = todoReducer(state, { type: 'add', title: 'b' });
    state = todoReducer(state, { type: 'toggle', id: 1 });
    expect(state.todos.map((t) => [t.title, t.done])).toEqual([
      ['a', true],
      ['b', false],
    ]);
    state = todoReducer(state, { type: 'clearCompleted' });
    expect(state.todos.map((t) => t.title)).toEqual(['b']);
    state = todoReducer(state, { type: 'remove', id: 2 });
    expect(state).toEqual({ todos: [], nextId: 3 });
  });

  it('never mutates the previous state (StrictMode may replay a reducer)', () => {
    const before = todoReducer(initialTodoState(), { type: 'add', title: 'a' });
    const snapshot = JSON.parse(JSON.stringify(before));
    todoReducer(before, { type: 'toggle', id: 1 });
    expect(before).toEqual(snapshot);
  });
});
