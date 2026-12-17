/**
 * Runs before every test file: boots Angular's testing platform in jsdom
 * WITHOUT zone.js, the same way the app runs (zoneless change detection).
 * setupZonelessTestEnv() provides provideExperimentalZonelessChangeDetection()
 * to every TestBed, so a test that forgets to update a signal, or relies on
 * zone.js noticing a plain property change, fails here just as the app would.
 *
 * @author Animesh Kumar Dubey
 */
import { setupZonelessTestEnv } from 'jest-preset-angular/setup-env/zoneless';

setupZonelessTestEnv();

beforeEach(() => {
  // The signed-in user lives in sessionStorage, which jsdom keeps between tests.
  sessionStorage.clear();
});
