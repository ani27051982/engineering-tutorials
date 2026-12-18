/**
 * Jest replaces Karma and Jasmine in this project: tests run in Node with
 * jsdom, so no browser is needed. jest-preset-angular compiles components
 * with the Angular JIT compiler.
 *
 * Unlike the Angular 12 project there is no ngcc global setup: Angular 13
 * publishes its packages as partially compiled Ivy code (ESM .mjs files,
 * which the preset transforms for Jest).
 *
 * Run one suite with `npm run test:unit`, `test:integration` or
 * `test:regression`; `npm test` runs all three.
 *
 * @author Animesh Kumar Dubey
 */
module.exports = {
  preset: 'jest-preset-angular',
  setupFilesAfterEnv: ['<rootDir>/tests/setup-jest.ts'],
  testMatch: ['<rootDir>/tests/**/*.spec.ts'],
  // The regression fixtures are read relative to the project folder.
  rootDir: __dirname,
  // Coverage (`npm run test:coverage`): every source file under src/, tested or not.
  collectCoverageFrom: ['<rootDir>/src/**/*.ts', '!<rootDir>/src/**/*.d.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
};
