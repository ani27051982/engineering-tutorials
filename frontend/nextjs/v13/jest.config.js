/**
 * Jest through next/jest: it compiles TypeScript/JSX with the same SWC
 * compiler as `next build`, loads next.config.js and .env files, and stubs
 * CSS and image imports.
 *
 * Components run in jsdom (the default below). Server code (route handlers,
 * middleware, the session module) opts into the Node environment with a
 * `@jest-environment node` docblock at the top of the file. Async Server
 * Components are plain async functions: tests await them and render the result.
 *
 * @author Animesh Kumar Dubey
 */
const nextJest = require('next/jest');

const createJestConfig = nextJest({ dir: './' });

module.exports = createJestConfig({
  testEnvironment: 'jsdom',
  setupFilesAfterEnv: ['<rootDir>/tests/setup.ts'],
  moduleNameMapper: {
    '^@/(.*)$': '<rootDir>/src/$1',
    // `server-only` throws when imported outside the react-server build; in
    // tests we are the server, so it becomes an empty module.
    '^server-only$': '<rootDir>/tests/helpers/empty.ts',
  },
  testMatch: ['<rootDir>/tests/**/*.spec.ts', '<rootDir>/tests/**/*.spec.tsx'],
  // Coverage (`npm run test:coverage`): every source file under src/, tested or not.
  collectCoverageFrom: ['<rootDir>/src/**/*.{ts,tsx}', '!<rootDir>/src/**/*.d.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
});
