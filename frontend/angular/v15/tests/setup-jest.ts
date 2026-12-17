/**
 * Runs before every test file: boots Angular's testing platform in jsdom
 * (zone.js, TestBed) and resets the browser session between tests.
 *
 * @author Animesh Kumar Dubey
 */
import 'jest-preset-angular/setup-jest';

beforeEach(() => {
  // The signed-in user lives in sessionStorage; start every test signed out.
  sessionStorage.clear();
});
