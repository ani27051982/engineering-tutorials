/**
 * NestJS database module configuring TypeORM with an in-memory sql.js SQLite
 * database, auto-loaded entities and schema synchronisation.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { TypeOrmModule } from '@nestjs/typeorm';

/**
 * The database: SQLite compiled to WebAssembly (sql.js), held in memory.
 *
 * - `type: 'sqljs'` needs no native build (unlike `sqlite3`/`better-sqlite3`)
 *   and starts empty on every boot, so each module seeds its own table from
 *   `data/*.json` in `onModuleInit` (see CatalogService, DashboardService).
 * - `autoLoadEntities: true` registers every entity that a module passes to
 *   `TypeOrmModule.forFeature([...])`, so this file never lists them.
 * - `synchronize: true` creates the tables from the entities at startup.
 *   That is fine for a tutorial with a throwaway in-memory database, and
 *   dangerous in production, where it can drop columns: use migrations there.
 */
@Module({
  imports: [
    TypeOrmModule.forRoot({
      type: 'sqljs',
      autoLoadEntities: true,
      synchronize: true,
      logging: false,
    }),
  ],
})
export class DatabaseModule {}
