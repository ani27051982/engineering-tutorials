/**
 * Runs before every test file: loads zone.js and boots Angular's testing
 * platform in jsdom (TestBed), then starts every test signed out.
 */
import 'jest-preset-angular/setup-jest';

beforeEach(() => {
  // The signed-in user lives in sessionStorage, which jsdom keeps between tests.
  sessionStorage.clear();
});
