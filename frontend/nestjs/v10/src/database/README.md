# database/: TypeORM on sql.js

Not a lesson, the infrastructure the lessons share. `DatabaseModule` opens
SQLite compiled to WebAssembly (`type: 'sqljs'`), in memory, so there is
nothing to install, nothing native to build, and every start (and every test)
begins with a fresh database. Each lesson module registers its own entity
with `TypeOrmModule.forFeature([...])`; `autoLoadEntities: true` collects
them, and each service seeds its table in `onModuleInit`.

`synchronize: true` creates the tables from the entities on startup. That is
for this tutorial only: on a real database it can drop columns and data.
Use migrations (`typeorm migration:generate`) in production.
