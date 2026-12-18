/**
 * One Jest config for every suite; the npm scripts pick the folder
 * (`jest tests/unit`, `jest tests/e2e`, ...). ts-jest compiles with the real
 * TypeScript compiler, so decorator metadata (which Nest's dependency
 * injection reads) is emitted exactly as `tsc` would.
 *
 * @author Animesh Kumar Dubey
 */
module.exports = {
  rootDir: '.',
  roots: ['<rootDir>/tests'],
  testEnvironment: 'node',
  testRegex: '.*\\.spec\\.ts$',
  moduleFileExtensions: ['js', 'json', 'ts'],
  transform: { '^.+\\.ts$': ['ts-jest', { tsconfig: 'tsconfig.json' }] },
  collectCoverageFrom: ['src/**/*.ts', '!src/main.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
};
