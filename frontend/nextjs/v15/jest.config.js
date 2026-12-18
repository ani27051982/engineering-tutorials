/**
 * Jest through next/jest: it compiles TypeScript/JSX with the same SWC
 * compiler as `next build`, loads next.config.ts and .env files, and stubs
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
  // jsdom plus Node's fetch/Request/TextEncoder: the App Router's <Form>
  // and the after()/route handler demos need those Web classes.
  testEnvironment: '<rootDir>/tests/helpers/jsdom-with-web-fetch.js',
  setupFilesAfterEnv: ['<rootDir>/tests/setup.ts'],
  moduleNameMapper: {
    '^@/(.*)$': '<rootDir>/src/$1',
    // `server-only` throws when imported outside the react-server build; in
    // tests we are the server, so it becomes an empty module.
    '^server-only$': '<rootDir>/tests/helpers/empty.ts',
    // `next/link` and `next/form` point at the Pages Router versions; Next's
    // bundler swaps in the App Router ones for this app. Do the same here.
    '^next/link$': '<rootDir>/node_modules/next/dist/client/app-dir/link.js',
    '^next/form$': '<rootDir>/node_modules/next/dist/client/app-dir/form.js',
    // ...whose router code imports the RSC client, which only runs inside a
    // webpack bundle. Tests never fetch RSC payloads, so it is a stub.
    '^react-server-dom-webpack/client$': '<rootDir>/tests/helpers/rsc-client-stub.ts',
  },
  testMatch: ['<rootDir>/tests/**/*.spec.ts', '<rootDir>/tests/**/*.spec.tsx'],
  // Coverage (`npm run test:coverage`): every source file under src/, tested or not.
  collectCoverageFrom: ['<rootDir>/src/**/*.{ts,tsx}', '!<rootDir>/src/**/*.d.ts'],
  coverageDirectory: '<rootDir>/coverage',
  coverageReporters: ['lcovonly', 'json-summary', 'text-summary'],
});
