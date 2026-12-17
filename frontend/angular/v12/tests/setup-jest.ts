/**
 * Runs before every test file: boots Angular's testing platform in jsdom
 * (zone.js, TestBed) and resets the browser session between tests.
 *
 * @author Animesh Kumar Dubey
 */

// Angular 12.1 added the option to destroy every test's components and
// modules after the test (catching leaks such as forgotten subscriptions).
// It is opt-in here and becomes the default in Angular 13.
(globalThis as unknown as { ngJest: unknown }).ngJest = {
  testEnvironmentOptions: { teardown: { destroyAfterEach: true } },
};
import 'jest-preset-angular/setup-jest';

beforeEach(() => {
  // The signed-in user lives in sessionStorage; start every test signed out.
  sessionStorage.clear();
});
