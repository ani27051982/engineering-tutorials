/**
 * Unit tests for ensureNamespace on the four real databases and for the
 * database-config runnable main. TypeORM's DataSource is replaced by a
 * recorder, so the tests check the admin connection and the exact DDL each
 * database gets without a server.
 *
 * @author Animesh Kumar Dubey
 */
import { DEFAULT_NAMESPACE, ensureNamespace, fromEnv, main } from '../../src/database/database-config';

interface Recorded {
  options: Record<string, unknown>;
  queries: string[];
  initialized: boolean;
  destroyed: boolean;
}

const mockConnections: Recorded[] = [];
const mockBehaviour = { failQuery: false };

jest.mock('typeorm', () => {
  const actual = jest.requireActual('typeorm');
  class RecordingDataSource {
    private readonly rec: Recorded;
    constructor(options: Record<string, unknown>) {
      this.rec = { options, queries: [], initialized: false, destroyed: false };
      mockConnections.push(this.rec);
    }
    async initialize() {
      this.rec.initialized = true;
      return this;
    }
    async query(sql: string) {
      if (mockBehaviour.failQuery) throw new Error('permission denied');
      this.rec.queries.push(sql);
      return [];
    }
    async destroy() {
      this.rec.destroyed = true;
    }
  }
  return { ...actual, DataSource: RecordingDataSource };
});

const env = (vars: Record<string, string>) => fromEnv(vars);
const ns = DEFAULT_NAMESPACE;

describe('ensureNamespace on a real database (unit, recorded connection)', () => {
  beforeEach(() => {
    mockConnections.length = 0;
    mockBehaviour.failQuery = false;
  });

  it('PostgreSQL: connects without the schema and creates it if missing', async () => {
    await ensureNamespace(env({ DB_TYPE: 'postgres', PG_HOST: 'db' }));
    expect(mockConnections).toHaveLength(1);
    const [c] = mockConnections;
    expect(c.options).toMatchObject({ type: 'postgres', host: 'db', schema: undefined, synchronize: false });
    expect(c.queries).toEqual([`CREATE SCHEMA IF NOT EXISTS "${ns}"`]);
    expect(c.initialized && c.destroyed).toBe(true);
  });

  it('MySQL: connects without a database and creates it in utf8mb4', async () => {
    await ensureNamespace(env({ DB_TYPE: 'mysql', DB_NAMESPACE: 't_other' }));
    const [c] = mockConnections;
    expect(c.options).toMatchObject({ type: 'mysql', database: undefined, synchronize: false });
    expect(c.queries).toEqual(['CREATE DATABASE IF NOT EXISTS `t_other` CHARACTER SET utf8mb4']);
    expect(c.destroyed).toBe(true);
  });

  it('SQL Server: connects to master, since the target database may not exist yet', async () => {
    await ensureNamespace(env({ DB_TYPE: 'sqlserver' }));
    const [c] = mockConnections;
    expect(c.options).toMatchObject({ type: 'mssql', database: 'master', synchronize: false });
    expect(c.queries).toEqual([`IF DB_ID(N'${ns}') IS NULL CREATE DATABASE [${ns}]`]);
  });

  it('Oracle: logs in as the administrator to create the app user with only the rights it needs', async () => {
    await ensureNamespace(env({ DB_TYPE: 'oracle', ORACLE_APP_PASSWORD: 'app-secret' }));
    const [c] = mockConnections;
    expect(c.options).toMatchObject({ type: 'oracle', username: 'system', password: 'tutorial', synchronize: false });
    expect(c.queries).toHaveLength(1);
    const user = ns.toUpperCase();
    expect(c.queries[0]).toContain(`WHERE username = '${user}'`);
    expect(c.queries[0]).toContain(`CREATE USER ${user} IDENTIFIED BY "app-secret" DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS`);
    expect(c.queries[0]).toContain(`GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE TO ${user}`);
  });

  it('Oracle: the administrator login comes from ORACLE_USER / ORACLE_PASSWORD', async () => {
    await ensureNamespace(env({ DB_TYPE: 'oracle', ORACLE_USER: 'admin', ORACLE_PASSWORD: 'pw' }));
    expect(mockConnections[0].options).toMatchObject({ username: 'admin', password: 'pw' });
  });

  it('closes the admin connection even when the DDL fails, and reports the failure', async () => {
    mockBehaviour.failQuery = true;
    await expect(ensureNamespace(env({ DB_TYPE: 'postgres' }))).rejects.toThrow('permission denied');
    expect(mockConnections[0].destroyed).toBe(true);
  });

  it('opens no connection at all for sql.js', async () => {
    await ensureNamespace(env({}));
    expect(mockConnections).toHaveLength(0);
  });
});

describe('database-config main (prints the resolved options)', () => {
  const saved = { ...process.env };
  let lines: string[];
  let spy: jest.SpyInstance;

  beforeEach(() => {
    lines = [];
    spy = jest.spyOn(console, 'log').mockImplementation((line: unknown) => {
      lines.push(String(line));
    });
  });

  afterEach(() => {
    spy.mockRestore();
    process.env = { ...saved };
  });

  it('names the type and namespace and hides the password', () => {
    process.env = { ...saved, DB_TYPE: 'postgresql', PG_PASSWORD: 'very-secret', DB_NAMESPACE: 't_print' };
    main();
    expect(lines[0]).toBe('DB_TYPE resolves to postgres, namespace t_print');
    const printed = JSON.parse(lines[1]);
    expect(printed).toMatchObject({ type: 'postgres', password: '***', schema: 't_print' });
    expect(lines.join('\n')).not.toContain('very-secret');
  });

  it('hides the password inside DATABASE_URL too', () => {
    process.env = { ...saved, DB_TYPE: 'mysql', DATABASE_URL: 'mysql://app:hunter2@db:3306/x' };
    main();
    expect(JSON.parse(lines[1]).url).toBe('mysql://app:***@db:3306/x');
    expect(lines.join('\n')).not.toContain('hunter2');
  });

  it('hides a password that itself contains : or @', () => {
    process.env = { ...saved, DB_TYPE: 'mysql', DATABASE_URL: 'mysql://app:hun:ter@2@db:3306/x' };
    main();
    expect(JSON.parse(lines[1]).url).toBe('mysql://app:***@db:3306/x');
  });

  it('prints sql.js options as they are when there is no password', () => {
    process.env = { ...saved };
    delete process.env.DB_TYPE;
    delete process.env.DB_NAMESPACE;
    main();
    expect(lines[0]).toBe(`DB_TYPE resolves to sqljs, namespace ${ns}`);
    expect(JSON.parse(lines[1])).toEqual({ type: 'sqljs', synchronize: true, logging: false });
  });
});
