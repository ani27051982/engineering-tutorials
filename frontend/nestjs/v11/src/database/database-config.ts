/**
 * Which database TypeORM talks to, chosen by the DB_TYPE environment variable:
 * sql.js in memory (the default, nothing to install), or a real PostgreSQL,
 * MySQL, Oracle or SQL Server server. Also creates this tutorial's own
 * namespace (schema, database or Oracle user) on a shared server.
 *
 * Run it to see the options the app would use (password hidden):
 *   DB_TYPE=postgres npx nest start --entryFile database/database-config
 *
 * @author Animesh Kumar Dubey
 */
import { DataSource, DataSourceOptions } from 'typeorm';

/** The databases this tutorial runs on. `sqljs` is the in-memory default. */
export type DbType = 'sqljs' | 'postgres' | 'mysql' | 'oracle' | 'mssql';

/**
 * Every object this folder creates lives in its own namespace, so it can share
 * one database server with the other tutorials (and with NestJS 10) without
 * touching their tables: a PostgreSQL schema, a MySQL database, an Oracle
 * user (in Oracle a schema IS a user) or a SQL Server database.
 */
export const DEFAULT_NAMESPACE = 't_nestjsv11';

/** Reads one setting; `process.env` in scripts, ConfigService inside Nest. */
export type EnvReader = (key: string) => string | undefined;

/** Reads from `process.env` (or any plain object of strings). */
export function fromEnv(env: Record<string, string | undefined> = process.env): EnvReader {
  return (key) => env[key];
}

/**
 * DB_TYPE also accepts the service names of databases/docker-compose.yml
 * (`postgresql`, `sqlserver`), so CI can pass them straight through.
 */
const ALIASES: Record<string, DbType> = {
  '': 'sqljs',
  sqljs: 'sqljs',
  postgres: 'postgres',
  postgresql: 'postgres',
  mysql: 'mysql',
  oracle: 'oracle',
  mssql: 'mssql',
  sqlserver: 'mssql',
};

/** The DB_TYPE setting as one of the five supported types; anything else is an error. */
export function resolveDbType(read: EnvReader = fromEnv()): DbType {
  const raw = (read('DB_TYPE') ?? '').trim().toLowerCase();
  const type = ALIASES[raw];
  if (!type) {
    throw new Error(`Unknown DB_TYPE ${raw}: use sqljs, postgres, mysql, oracle or mssql`);
  }
  return type;
}

/** True when DB_TYPE points at a real server, the switch for the database e2e tests. */
export function isRealDatabase(read: EnvReader = fromEnv()): boolean {
  return resolveDbType(read) !== 'sqljs';
}

/** The namespace for this run: DB_NAMESPACE, or `t_nestjsv11`. */
export function namespaceOf(read: EnvReader = fromEnv()): string {
  const ns = read('DB_NAMESPACE') || DEFAULT_NAMESPACE;
  // It is spliced into CREATE SCHEMA / CREATE DATABASE / CREATE USER, which
  // cannot take bind parameters, so allow plain identifiers only.
  if (!/^[A-Za-z][A-Za-z0-9_]{0,29}$/.test(ns)) throw new Error(`DB_NAMESPACE ${ns} is not a plain identifier`);
  return ns;
}

const num = (value: string | undefined, fallback: number) => (value ? Number(value) : fallback);

/** Password of the Oracle user the app logs in as (ORACLE_APP_PASSWORD, default `tutorial`). */
function oracleAppPassword(read: EnvReader): string {
  const password = read('ORACLE_APP_PASSWORD') || 'tutorial';
  // It goes into CREATE USER ... IDENTIFIED BY "...", which takes no binds.
  if (/["']/.test(password)) throw new Error('ORACLE_APP_PASSWORD must not contain quotes');
  return password;
}

/**
 * The TypeORM options for the chosen database, without entities (the Nest
 * module adds `autoLoadEntities`, the demo lists them).
 *
 * Defaults are the throwaway credentials of databases/docker-compose.yml.
 * Every value can be overridden through the environment (PG_*, MYSQL_*,
 * ORACLE_*, MSSQL_*), which is how CI points at its own containers. On
 * Oracle, ORACLE_USER / ORACLE_PASSWORD are the administrator that creates
 * the app's user; the app itself logs in as that user (ORACLE_APP_PASSWORD).
 * Never put a real password in a default.
 *
 * `synchronize: true` is kept on every database, as in the sql.js original:
 * TypeORM compares the entities with the live tables at startup and runs the
 * CREATE / ALTER statements itself. That suits a tutorial whose tables belong
 * to it alone; in production use migrations (see the README).
 */
export function databaseOptions(read: EnvReader = fromEnv()): DataSourceOptions {
  const type = resolveDbType(read);
  const namespace = namespaceOf(read);
  const common = { synchronize: true, logging: read('DB_LOGGING') === 'true' } as const;

  switch (type) {
    case 'sqljs':
      // The original setup, unchanged: SQLite compiled to WebAssembly, in memory.
      return { type: 'sqljs', ...common };

    case 'postgres':
      return {
        type: 'postgres',
        // DATABASE_URL (postgres://user:pass@host:5432/db) wins over the parts.
        url: read('DATABASE_URL') || undefined,
        host: read('PG_HOST') || 'localhost',
        port: num(read('PG_PORT'), 5432),
        username: read('PG_USER') || 'tutorial',
        password: read('PG_PASSWORD') || 'tutorial',
        database: read('PG_DATABASE') || 'tutorial',
        // Tables go into our own schema instead of `public`.
        schema: namespace,
        ...common,
      };

    case 'mysql':
      return {
        type: 'mysql',
        url: read('DATABASE_URL') || undefined,
        host: read('MYSQL_HOST') || '127.0.0.1',
        port: num(read('MYSQL_PORT'), 3306),
        username: read('MYSQL_USER') || 'root',
        password: read('MYSQL_PASSWORD') || 'tutorial',
        // In MySQL "schema" and "database" are the same thing.
        database: namespace,
        // utf8mb4 is real UTF-8 (MySQL's old `utf8` stops at 3 bytes: no emoji).
        charset: 'utf8mb4',
        // Read and write DATETIME values as UTC, not in the Node process's zone.
        timezone: 'Z',
        // MySQL 8.4 logs in with caching_sha2_password. The first login after a
        // server start needs the password sent safely: over TLS, or encrypted
        // with the server's RSA key, which mysql2 refuses to fetch over plain TCP.
        // So connect over TLS. The container makes its own self-signed
        // certificate, hence rejectUnauthorized: false here; against a real
        // server, pass its CA instead (ssl: { ca: ... }).
        ssl: { rejectUnauthorized: false },
        ...common,
      };

    case 'oracle':
      return {
        type: 'oracle',
        host: read('ORACLE_HOST') || 'localhost',
        port: num(read('ORACLE_PORT'), 1521),
        // Oracle 23ai Free names its pluggable database FREEPDB1.
        serviceName: read('ORACLE_SERVICE') || 'FREEPDB1',
        // In Oracle a schema IS a user, and the app logs in as its own user
        // (created by ensureNamespace), which owns the tables. Do not try
        // `schema:` with an admin login instead: TypeORM 0.3 reads from that
        // schema but synchronize still creates the tables in the login's own.
        username: namespace.toUpperCase(),
        password: oracleAppPassword(read),
        ...common,
      };

    case 'mssql':
      return {
        type: 'mssql',
        host: read('MSSQL_HOST') || 'localhost',
        port: num(read('MSSQL_PORT'), 1433),
        username: read('MSSQL_USER') || 'sa',
        password: read('MSSQL_PASSWORD') || 'Tutorial_Pass1',
        database: namespace,
        options: {
          // The driver encrypts by default; the container's certificate is
          // self-signed, so trust it here. Never set this against a real server.
          encrypt: true,
          trustServerCertificate: read('MSSQL_TRUST_SERVER_CERTIFICATE') !== 'false',
        },
        ...common,
      };
  }
}

/**
 * Creates the namespace if it is missing, through a short-lived connection
 * that does not depend on it. Idempotent, so every start (and every test run)
 * may call it. In production a DBA or an infrastructure script owns this step
 * and the app's user gets no right to create schemas at all.
 */
export async function ensureNamespace(read: EnvReader = fromEnv()): Promise<void> {
  const options = databaseOptions(read);
  const ns = namespaceOf(read);
  let admin: DataSourceOptions;
  let statements: string[];

  switch (options.type) {
    case 'postgres':
      admin = { ...options, schema: undefined, synchronize: false };
      statements = [`CREATE SCHEMA IF NOT EXISTS "${ns}"`];
      break;
    case 'mysql':
      admin = { ...options, database: undefined, synchronize: false };
      statements = [`CREATE DATABASE IF NOT EXISTS \`${ns}\` CHARACTER SET utf8mb4`];
      break;
    case 'mssql':
      // Connect to `master`: the target database may not exist yet.
      admin = { ...options, database: 'master', synchronize: false };
      statements = [`IF DB_ID(N'${ns}') IS NULL CREATE DATABASE [${ns}]`];
      break;
    case 'oracle': {
      // Log in as the administrator (ORACLE_USER, `system` in the container)
      // only to create the app's user, with just the rights it needs: log in,
      // create tables and sequences (identity columns use one), and space in
      // the USERS tablespace.
      admin = {
        ...options,
        username: read('ORACLE_USER') || 'system',
        password: read('ORACLE_PASSWORD') || 'tutorial',
        synchronize: false,
      };
      const user = ns.toUpperCase();
      statements = [
        `DECLARE n NUMBER; BEGIN
           SELECT COUNT(*) INTO n FROM all_users WHERE username = '${user}';
           IF n = 0 THEN
             EXECUTE IMMEDIATE 'CREATE USER ${user} IDENTIFIED BY "${oracleAppPassword(read)}" DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS';
             EXECUTE IMMEDIATE 'GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE TO ${user}';
           END IF;
         END;`,
      ];
      break;
    }
    default:
      return; // sql.js: a fresh in-memory database has nothing to create
  }

  const ds = new DataSource(admin);
  await ds.initialize();
  try {
    for (const sql of statements) await ds.query(sql);
  } finally {
    await ds.destroy();
  }
}

/** Prints the resolved options with the password hidden. */
export function main(): void {
  const options = { ...databaseOptions() } as Record<string, unknown>;
  if (options.password) options.password = '***';
  // Up to the last @: a password may contain : or @ itself.
  if (typeof options.url === 'string') options.url = options.url.replace(/(\/\/[^:]*):.*@/, '$1:***@');
  console.log(`DB_TYPE resolves to ${resolveDbType()}, namespace ${namespaceOf()}`);
  console.log(JSON.stringify(options, null, 2));
}

if (require.main === module) main();
