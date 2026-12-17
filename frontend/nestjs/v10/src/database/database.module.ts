/**
 * NestJS database module configuring TypeORM from the environment: an
 * in-memory sql.js SQLite database by default, or PostgreSQL, MySQL, Oracle or
 * SQL Server when DB_TYPE says so, with auto-loaded entities and schema
 * synchronisation.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { TypeOrmModule, TypeOrmModuleOptions } from '@nestjs/typeorm';
import { databaseOptions, ensureNamespace } from './database-config';

/**
 * The database. Which one is decided by `DB_TYPE` (see database-config.ts):
 *
 * - unset or `sqljs`: SQLite compiled to WebAssembly (sql.js), held in memory.
 *   `type: 'sqljs'` needs no native build (unlike `sqlite3`/`better-sqlite3`)
 *   and starts empty on every boot, so each module seeds its own table from
 *   `data/*.json` in `onModuleInit` (see CatalogService, DashboardService).
 *   Every default test runs on this.
 * - `postgres`, `mysql`, `oracle`, `mssql`: a real server. The same entities,
 *   services and seeding run unchanged; the tables live in this tutorial's own
 *   namespace and survive restarts, so seeding only happens the first time.
 *
 * `forRootAsync` instead of `forRoot`: the factory runs after ConfigModule has
 * loaded `.env`, so DB_TYPE may come from there too, and it can await the
 * one-off "create the schema if missing" step before TypeORM connects.
 *
 * - `autoLoadEntities: true` registers every entity that a module passes to
 *   `TypeOrmModule.forFeature([...])`, so this file never lists them.
 * - `synchronize: true` creates (and alters) the tables from the entities at
 *   startup. Fine for a tutorial that owns its tables, dangerous in
 *   production, where it can drop a column with its data: use migrations there.
 */
@Module({
  imports: [
    TypeOrmModule.forRootAsync({
      inject: [ConfigService],
      useFactory: async (config: ConfigService): Promise<TypeOrmModuleOptions> => {
        const read = (key: string) => config.get<string>(key);
        await ensureNamespace(read);
        return {
          ...databaseOptions(read),
          autoLoadEntities: true,
          // @nestjs/typeorm retries a failed connection 9 times, 3 s apart, by
          // default: half a minute of silence when the server is not running.
          retryAttempts: 2,
          retryDelay: 1000,
        };
      },
    }),
  ],
})
export class DatabaseModule {}
