/**
 * Unit tests for database-config: DB_TYPE parsing and the TypeORM options per
 * database, with no database connection.
 *
 * @author Animesh Kumar Dubey
 */
import {
  DEFAULT_NAMESPACE,
  databaseOptions,
  ensureNamespace,
  fromEnv,
  isRealDatabase,
  namespaceOf,
  resolveDbType,
} from '../../src/database/database-config';

const env = (vars: Record<string, string>) => fromEnv(vars);

describe('database-config (unit)', () => {
  it('defaults to sql.js, configured exactly as before the databases were added', () => {
    expect(resolveDbType(env({}))).toBe('sqljs');
    expect(isRealDatabase(env({}))).toBe(false);
    expect(databaseOptions(env({}))).toEqual({ type: 'sqljs', synchronize: true, logging: false });
  });

  it('accepts the five types, any case, and the docker-compose service names', () => {
    expect(resolveDbType(env({ DB_TYPE: 'Postgres' }))).toBe('postgres');
    expect(resolveDbType(env({ DB_TYPE: 'postgresql' }))).toBe('postgres');
    expect(resolveDbType(env({ DB_TYPE: 'mysql' }))).toBe('mysql');
    expect(resolveDbType(env({ DB_TYPE: 'oracle' }))).toBe('oracle');
    expect(resolveDbType(env({ DB_TYPE: 'sqlserver' }))).toBe('mssql');
    expect(isRealDatabase(env({ DB_TYPE: 'mssql' }))).toBe(true);
  });

  it('rejects an unknown DB_TYPE instead of silently falling back to sql.js', () => {
    expect(() => resolveDbType(env({ DB_TYPE: 'mariadb' }))).toThrow('Unknown DB_TYPE mariadb');
  });

  it('uses the local container defaults, in this folder’s own namespace', () => {
    expect(databaseOptions(env({ DB_TYPE: 'postgres' }))).toMatchObject({
      type: 'postgres', host: 'localhost', port: 5432, username: 'tutorial', database: 'tutorial', schema: DEFAULT_NAMESPACE,
    });
    expect(databaseOptions(env({ DB_TYPE: 'mysql' }))).toMatchObject({
      type: 'mysql', host: '127.0.0.1', port: 3306, username: 'root', database: DEFAULT_NAMESPACE, timezone: 'Z',
    });
    expect(databaseOptions(env({ DB_TYPE: 'mssql' }))).toMatchObject({
      type: 'mssql', host: 'localhost', port: 1433, username: 'sa', database: DEFAULT_NAMESPACE,
      options: { encrypt: true, trustServerCertificate: true },
    });
  });

  it('on Oracle logs in as the namespace user, not as the administrator', () => {
    const options = databaseOptions(env({ DB_TYPE: 'oracle', ORACLE_USER: 'admin', ORACLE_APP_PASSWORD: 'secret' }));
    expect(options).toMatchObject({ type: 'oracle', serviceName: 'FREEPDB1', username: 'T_NESTJSV10', password: 'secret' });
    expect(() => databaseOptions(env({ DB_TYPE: 'oracle', ORACLE_APP_PASSWORD: 'a"b' }))).toThrow('must not contain quotes');
  });

  it('reads every connection setting from the environment (how CI points at its containers)', () => {
    const options = databaseOptions(
      env({ DB_TYPE: 'postgres', PG_HOST: 'db', PG_PORT: '6543', PG_USER: 'u', PG_PASSWORD: 'p', PG_DATABASE: 'd', DB_NAMESPACE: 'ns1', DB_LOGGING: 'true' }),
    );
    expect(options).toMatchObject({ host: 'db', port: 6543, username: 'u', password: 'p', database: 'd', schema: 'ns1', logging: true });
  });

  it('allows only plain identifiers as a namespace, since it is spliced into DDL', () => {
    expect(namespaceOf(env({ DB_NAMESPACE: 't_mine' }))).toBe('t_mine');
    expect(() => namespaceOf(env({ DB_NAMESPACE: 'x; DROP TABLE product' }))).toThrow('not a plain identifier');
  });

  it('ensureNamespace has nothing to do for sql.js and opens no connection', async () => {
    await expect(ensureNamespace(env({}))).resolves.toBeUndefined();
  });
});
