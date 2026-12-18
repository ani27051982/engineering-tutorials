/**
 * Jest through next/jest: it compiles TypeScript/JSX with the same SWC
 * compiler as `next build`, loads next.config.js and .env files, and stubs
 * CSS and image imports.
 *
 * Components run in jsdom (the default below). Server code (API routes,
 * getServerSideProps, middleware, the session module) opts into the Node
 * environment with a `@jest-environment node` docblock at the top of the file.
 *
 * @author Animesh Kumar Dubey
 */
const nextJest = require('next/jest');

const createJestConfig = nextJest({ dir: './' });

module.exports = createJestConfig({
  testEnvironment: 'jsdom',
  setupFilesAfterEnv: ['<rootDir>/tests/setup.ts'],
  // next/jest 12 does not read tsconfig "paths", so the @/ alias is repeated here.
  moduleNameMapper: { '^@/(.*)$': '<rootDir>/src/$1' },
  testMatch: ['<rootDir>/tests/**/*.spec.ts', '<rootDir>/tests/**/*.spec.tsx'],
  // Coverage (`npm run test:coverage`): every source file under src/, tested or not.
  collectCoverageFrom: ['<rootDir>/src/**/*.{ts,tsx}', '!<rootDir>/src/**/*.d.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
});
