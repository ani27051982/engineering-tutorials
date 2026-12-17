/**
 * One headline change of the release, as `GET /api/whats-new` lists it.
 *
 * @author Animesh Kumar Dubey
 */
export interface Feature {
  id: string;
  title: string;
  summary: string;
  /** Path of the endpoint that demonstrates it, when there is one. */
  demo: string | null;
}

/** NestJS 10.0.0 (June 2023): the changes this folder demonstrates or mentions. */
export const FEATURES: Feature[] = [
  {
    id: 'swc-builder',
    title: 'SWC builder',
    summary:
      'nest build and nest start can compile with SWC (a Rust compiler) instead of tsc: set compilerOptions.builder to "swc" ' +
      'in nest-cli.json and install @swc/cli and @swc/core. SWC only strips types, so add --type-check (or typeCheck: true) ' +
      'to keep type errors fatal.',
    demo: '/api/whats-new/build',
  },
  {
    id: 'cache-manager-package',
    title: 'CacheModule moved to @nestjs/cache-manager',
    summary:
      'CacheModule, CacheInterceptor and @CacheTTL left @nestjs/common for the separate @nestjs/cache-manager package ' +
      '(with cache-manager 5, whose TTLs are in milliseconds).',
    demo: '/api/whats-new/cached-clock',
  },
  {
    id: 'override-module',
    title: 'Override whole modules in tests',
    summary:
      'Test.createTestingModule(...).overrideModule(A).useModule(B) swaps a module (with all its providers) in a test, ' +
      'where earlier versions could only override single providers.',
    demo: null,
  },
  {
    id: 'requirements',
    title: 'Node.js 16+ and TypeScript 4.8+',
    summary: 'Nest 10 dropped Node.js 12 and 14 and needs TypeScript 4.8 or newer (this folder uses TypeScript 5.7 on Node 20).',
    demo: '/api/whats-new/runtime',
  },
  {
    id: 'redis-wildcards',
    title: 'Redis wildcard subscriptions (microservices)',
    summary:
      'The Redis transporter accepts wildcards: true, so a handler for "orders.*" receives "orders.created" and ' +
      '"orders.refunded" (it uses PSUBSCRIBE). Mentioned only: this API has no microservices.',
    demo: null,
  },
];
