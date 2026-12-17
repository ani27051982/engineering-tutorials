/**
 * Runs before every test file: adds the jest-dom matchers (toBeDisabled,
 * toHaveTextContent, ...) and resets the browser storage the app uses, so
 * one test's signed-in user never leaks into the next.
 *
 * @author Animesh Kumar Dubey
 */
import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

afterEach(() => {
  cleanup();
  sessionStorage.clear();
  window.history.replaceState(null, '', '/');
});
