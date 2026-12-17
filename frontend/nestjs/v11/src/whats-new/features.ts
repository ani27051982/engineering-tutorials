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

/** NestJS 11.0.0 (January 2025): the changes this folder demonstrates or mentions. */
export const FEATURES: Feature[] = [
  {
    id: 'express-5',
    title: 'Express 5 by default',
    summary:
      '@nestjs/platform-express now runs Express 5 (path-to-regexp 8). A bare "*" is no longer a valid route: name the ' +
      'wildcard ("docs/*path"), and write optional parts as "{/:id}". The wildcard arrives as an array of segments.',
    demo: '/api/whats-new/docs/guide/getting-started',
  },
  {
    id: 'json-logging',
    title: 'JSON logging in ConsoleLogger',
    summary:
      'new ConsoleLogger({ json: true }) prints one JSON object per line ({ level, pid, timestamp, message, context }), ' +
      'ready for log shippers. Start this app with LOG_FORMAT=json to see it.',
    demo: '/api/whats-new/json-log?message=hello',
  },
  {
    id: 'parse-date-pipe',
    title: 'ParseDatePipe',
    summary:
      'Turns a query or route parameter into a Date and answers 400 for an invalid one. It first shipped in a late 10.4 ' +
      'patch (10.4.10) and is part of the 11 line; this folder uses it on GET /api/orders?from=YYYY-MM-DD.',
    demo: '/api/orders?from=2026-11-20',
  },
  {
    id: 'cache-manager-keyv',
    title: 'cache-manager v6+ with Keyv',
    summary:
      '@nestjs/cache-manager 3 needs cache-manager 6 or later, which stores through Keyv adapters ' +
      '(CacheModule.register({ stores: [new Keyv()] })) instead of the old store packages. TTLs stay in milliseconds.',
    demo: '/api/whats-new/cached-clock',
  },
  {
    id: 'faster-startup',
    title: 'Faster startup with new module keys',
    summary:
      'Module tokens are no longer computed by hashing each module\'s whole metadata; dynamic modules get a cheap ' +
      'reference-based key, which makes bootstrapping large apps noticeably faster. Nothing to change in your code.',
    demo: null,
  },
  {
    id: 'node-20',
    title: 'Node.js 20 or newer',
    summary: 'Nest 11 dropped Node.js 16 and 18. This folder runs on Node 22.',
    demo: '/api/whats-new/runtime',
  },
  {
    id: 'reverse-shutdown-hooks',
    title: 'Termination hooks run in reverse order',
    summary:
      'OnModuleDestroy, BeforeApplicationShutdown and OnApplicationShutdown now run in the reverse order of ' +
      'initialisation, so a module shuts down before the modules it depends on.',
    demo: null,
  },
];
