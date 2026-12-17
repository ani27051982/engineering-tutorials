# Contract: how every project folder is laid out

Each version folder (`frontend/<framework>/v<NN>`) is a complete, standalone
project: copy it out of the repo, run `npm ci`, and it works.

```
frontend/<framework>/v<NN>/
├── .nvmrc              Node.js major version this version is built and tested with
├── e2e.json            {"title": "Angular 17"}: what the shared Playwright suite expects (not NestJS)
├── Makefile            the same targets in every project (below)
├── README.md           the version's lesson page (below)
├── package.json        exact versions (no ^ or ~ on framework packages), lockfile committed
├── src/                the app; the five lessons are folders named
│                       todos/ catalog/ auth/ dashboard/ whats-new/
│                       (each with a short README.md), plus the synced logic/ folder
├── public/api/         demo data (Angular, React; generated, do not edit)
├── data/               demo data (Next.js, NestJS; generated, do not edit)
└── tests/
    ├── unit/           one piece in isolation
    ├── integration/    several pieces together: the app with its router, the HTTP layer, the guard
    ├── regression/     logic.regression.spec.ts + fixtures.ts are synced, do not edit;
    │                   add named bug regressions as other files here
    └── e2e/            NestJS only (supertest over real HTTP); the frontends share frontend/e2e
```

## Makefile targets

```
make install            npm ci
make build              production build
make test-unit          tests/unit
make test-integration   tests/integration
make test-regression    tests/regression (shared fixtures + named regressions)
make test               the three suites above
make test-e2e           browser journeys (frontend/e2e, needs Node 20+ and Chromium) or supertest (NestJS)
make dev                development server
```

## Lesson README

Every version README has: what the version is (release date, headline
changes), how to run it (Node version, commands), a table of the lessons with
their files and the concepts each one shows, the What's new demos, an
"Upgrading from v<NN-1>" section listing what changed in this code compared
with the previous folder, how the tests are organised, and common mistakes.
