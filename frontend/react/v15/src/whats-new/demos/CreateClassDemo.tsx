/**
 * Demo comparing an autobound createReactClass counter with an ES6 class
 * counter using a class-property arrow handler.
 *
 * @author Animesh Kumar Dubey
 */
import createReactClass from 'create-react-class';
import React, { Component } from 'react';

/**
 * The pre-ES6 way: `createReactClass` (before 15.5, `React.createClass`).
 * `getInitialState` instead of a constructor, and every method is
 * *autobound*, so `onClick={this.increment}` just works.
 */
export const CreateClassCounter = createReactClass<{}, { count: number }>({
  displayName: 'CreateClassCounter',
  getInitialState() {
    return { count: 0 };
  },
  increment() {
    this.setState((prev: { count: number }) => ({ count: prev.count + 1 }));
  },
  render() {
    return (
      <button type="button" onClick={this.increment}>
        createReactClass: <span data-testid="create-class-count">{this.state.count}</span>
      </button>
    );
  },
});

/**
 * The ES6 class way. Methods are *not* bound: `onClick={this.increment}` on
 * a prototype method would call it with `this === undefined`. Bind in the
 * constructor, or (as here) use a class-property arrow function.
 */
export class ClassCounter extends Component<{}, { count: number }> {
  state = { count: 0 };

  increment = () => this.setState((prev) => ({ count: prev.count + 1 }));

  render() {
    return (
      <button type="button" onClick={this.increment}>
        ES6 class: <span data-testid="es6-class-count">{this.state.count}</span>
      </button>
    );
  }
}

/**
 * React 15.5: `React.createClass` moves to the `create-react-class`
 * package, and ES6 classes become the recommended way to write components.
 * Both counters behave the same.
 */
export class CreateClassDemo extends Component<{}, {}> {
  render() {
    return (
      <div className="row">
        <CreateClassCounter />
        <ClassCounter />
      </div>
    );
  }
}
