/**
 * Jest replaces Karma and Jasmine in this project: tests run in Node with
 * jsdom, so no browser is needed. jest-preset-angular compiles components the
 * way the Angular CLI would and loads Angular's .mjs packages.
 *
 * `npm run test:unit`, `test:integration` and `test:regression` run one
 * folder; `npm test` runs all three.
 *
 * @author Animesh Kumar Dubey
 */
module.exports = {
  preset: 'jest-preset-angular',
  rootDir: __dirname,
  setupFilesAfterEnv: ['<rootDir>/tests/setup-jest.ts'],
  testMatch: ['<rootDir>/tests/**/*.spec.ts'],
  // Coverage (`npm run test:coverage`): every source file under src/, tested or not.
  collectCoverageFrom: ['<rootDir>/src/**/*.ts', '!<rootDir>/src/**/*.d.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
};
