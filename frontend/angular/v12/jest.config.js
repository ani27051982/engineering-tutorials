/**
 * Jest replaces Karma and Jasmine in this project: tests run in Node with
 * jsdom, so no browser is needed. jest-preset-angular compiles components
 * with the Angular JIT compiler.
 *
 * Angular 12 still publishes its packages in the View Engine format, so the
 * global setup runs ngcc once to convert node_modules to Ivy before the
 * tests start (the CLI does the same before `ng build`). From Angular 13 on
 * packages ship as Ivy and this step disappears.
 *
 * Run one suite with `npm run test:unit`, `test:integration` or
 * `test:regression`; `npm test` runs all three.
 *
 * @author Animesh Kumar Dubey
 */
module.exports = {
  preset: 'jest-preset-angular',
  globalSetup: 'jest-preset-angular/global-setup',
  setupFilesAfterEnv: ['<rootDir>/tests/setup-jest.ts'],
  testMatch: ['<rootDir>/tests/**/*.spec.ts'],
  // The regression fixtures are read relative to the project folder.
  rootDir: __dirname,
  // Coverage (`npm run test:coverage`): every source file under src/, tested or not.
  collectCoverageFrom: ['<rootDir>/src/**/*.ts', '!<rootDir>/src/**/*.d.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
};
