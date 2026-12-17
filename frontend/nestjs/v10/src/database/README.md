# database/: TypeORM on sql.js, PostgreSQL, MySQL, Oracle and SQL Server

Not a lesson, the infrastructure the lessons share. `DatabaseModule` opens
the database that `DB_TYPE` names. By default that is SQLite compiled to
WebAssembly (`type: 'sqljs'`), in memory, so there is nothing to install,
nothing native to build, and every start (and every test) begins with a
fresh database. With `DB_TYPE=postgres`, `mysql`, `oracle` or `mssql` the
same entities and services run on a real server, in this folder's own
namespace (`t_nestjsv10`).

| File | Role |
|---|---|
| `database-config.ts` | `databaseOptions()`: DB_TYPE and the PG_* / MYSQL_* / ORACLE_* / MSSQL_* variables to TypeORM options; `ensureNamespace()`: creates the schema, database or Oracle user once; `main` prints the resolved options |
| `database.module.ts` | `TypeOrmModule.forRootAsync`: waits for `ConfigService` (so `.env` counts) and for `ensureNamespace()`, then connects |
| `demo.ts` | runnable example with plain TypeORM (`make db-demo DB=postgres`): save, find with `take`, a `SUM()` with the QueryBuilder, a committed and a rolled-back transaction |

Each lesson module registers its own entity with
`TypeOrmModule.forFeature([...])`; `autoLoadEntities: true` collects them,
and each service seeds its table in `onModuleInit` when it is empty.

```ts
TypeOrmModule.forRootAsync({
  inject: [ConfigService],
  useFactory: async (config: ConfigService) => {
    const read = (key: string) => config.get<string>(key);
    await ensureNamespace(read);                       // CREATE SCHEMA IF NOT EXISTS ...
    return { ...databaseOptions(read), autoLoadEntities: true };
  },
}),
```

`synchronize: true` creates (and alters) the tables from the entities on
startup. That is for this tutorial only: on a database whose data you keep
it can drop a column to change its type. Use migrations in production. The
trade-off, the column types per database, the driver quirks and how to run
each database are in the folder README's
[Databases](../../README.md#databases) section.

## Common mistakes

- `forRoot({ type: process.env.DB_TYPE, ... })`: the decorator runs when the
  file is imported, before ConfigModule has read `.env`. `forRootAsync` with
  `inject: [ConfigService]` runs after it.
- On Oracle, logging in as `system` with `schema: 'T_...'`: TypeORM reads
  from that schema but creates the tables in `system`'s own. Log in as the
  schema's user.
- Forgetting `await dataSource.destroy()` in a script: the pool keeps Node
  alive.
