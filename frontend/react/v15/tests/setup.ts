/**
 * Runs before every test file: adds the jest-dom matchers (toBeDisabled,
 * toHaveTextContent, ...), unmounts what the test rendered, and resets the
 * browser storage the app uses, so one test's signed-in user never leaks
 * into the next.
 *
 * @author Animesh Kumar Dubey
 */
import '@testing-library/jest-dom/vitest';
import { afterEach } from 'vitest';
import { cleanup } from './helpers/render';

afterEach(() => {
  cleanup();
  sessionStorage.clear();
  window.history.replaceState(null, '', '/');
});
