/**
 * Runs before every test file: boots Angular's testing platform in jsdom
 * (zone.js, TestBed) and resets the browser session between tests.
 *
 * Angular 13 made `teardown: { destroyAfterEach: true }` the default, so the
 * opt-in the Angular 12 project needed here is gone: TestBed destroys every
 * test's components and modules after the test.
 *
 * @author Animesh Kumar Dubey
 */
import 'jest-preset-angular/setup-jest';

beforeEach(() => {
  // The signed-in user lives in sessionStorage; start every test signed out.
  sessionStorage.clear();
});
