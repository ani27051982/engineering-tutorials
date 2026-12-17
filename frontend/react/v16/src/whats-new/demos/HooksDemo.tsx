/**
 * Hooks demo with a click counter, a custom useToggle hook and an effect that
 * syncs the document title.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useEffect, useState } from 'react';

/** A custom hook: reusable stateful logic, the thing classes could not share. */
export function useToggle(initial = false): [boolean, () => void] {
  const [on, setOn] = useState(initial);
  return [on, () => setOn((v) => !v)];
}

/**
 * Hooks (16.8, February 2019): state and effects in function components.
 * `useState` replaces this.state, `useEffect` replaces componentDidMount /
 * DidUpdate / WillUnmount in one place, and custom hooks share logic
 * between components without HOCs or render props.
 */
export function HooksDemo() {
  const [count, setCount] = useState(0);
  const [loud, toggleLoud] = useToggle();
  // Derived from state during render: no extra state, no effect needed.
  const message = count === 0 ? 'Not clicked yet' : `Clicked ${count} time${count === 1 ? '' : 's'}`;

  // An effect is for syncing with something outside React: here the tab's
  // title. It runs after every render where `count` changed, and the
  // cleanup restores the old title when the demo unmounts.
  useEffect(() => {
    const previous = document.title;
    document.title = message;
    return () => {
      document.title = previous;
    };
  }, [message]);

  return (
    <>
      <button type="button" onClick={() => setCount((c) => c + 1)}>
        Click me
      </button>{' '}
      <button type="button" onClick={toggleLoud}>
        Toggle loud
      </button>
      <p data-testid="hooks-message">{loud ? message.toUpperCase() : message}</p>
    </>
  );
}
