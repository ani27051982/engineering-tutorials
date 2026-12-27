# Security: users, roles, GRANT/REVOKE and row-level security

Author: Animesh Kumar Dubey

Database security starts with **least privilege**: every application and person connects
with an account that can do exactly its job and nothing more. Privileges are granted to
**roles**, roles are granted to **users**, and the database checks every statement against
them. On top of that, **row-level security** filters which rows of a table each user sees.
This lesson creates roles and users, grants table and column privileges, proves what an
account can and cannot do, and hides rows per user, on all four databases.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../seed`](../seed) (employees, departments, orders) plus a `project_notes` table |
| Checked results | [`expected.json`](expected.json) (roles, memberships, grants) plus one override per database, see below |

## How it works

The same plan runs everywhere:

1. Create two roles, `t_sec_reader` and `t_sec_writer`, and three accounts, `t_sec_app`,
   `t_sec_alice` and `t_sec_bob`. The app gets both roles, Alice and Bob get the reader role.
2. The reader may read `departments` and **only some columns** of `employees`
   (`emp_id`, `first_name`, `last_name`, `dept_id`), never `salary` or `email`.
3. The writer may read and insert `orders` and update **only the `status` column**. The script
   grants `UPDATE` on the whole table, then `REVOKE`s it and grants the column, to show both.
4. Catalog queries list the roles, memberships and grants (the checked results).
5. Where the database lets one session act as another account, the script does so and shows
   allowed statements working and forbidden ones failing (`-- expect-error`).
6. Row-level security on `project_notes`: Alice sees only Alice's notes, Bob only Bob's, and
   neither may insert a note owned by the other.

### Where accounts live

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Account | a role `WITH LOGIN` | `'user'@'host'` | a user (also a schema) | a server **login** mapped to a database **user** |
| Scope | whole server (cluster) | whole server | one pluggable database (PDB) | login: instance; user: one database |
| Schema | namespace inside a database, has an owner | same thing as a database | the set of objects a user owns | namespace inside a database, has an owner (`dbo`) |
| Object owner | the creating role; only it (or a superuser) may ALTER/DROP | no owner concept, only privileges | the schema | the schema's owner |

Because accounts are shared by the whole server (or PDB), the lesson names them `t_sec_...`,
drops them before creating them and drops them again at the end. SQL Server creates only
database users `WITHOUT LOGIN`, which disappear with the lesson database.

### Trying an account out inside one session

| | How | In this lesson |
|---|---|---|
| PostgreSQL | `SET ROLE t_sec_app` ... `RESET ROLE` (a superuser may switch to any role) | yes, checked |
| SQL Server | `EXECUTE AS USER = 't_sec_app'` ... `REVERT` | yes, checked |
| MySQL | not possible: `SET ROLE` only switches between roles granted to the current account | catalog only, plus `SHOW GRANTS ... USING` |
| Oracle | not possible: `ALTER SESSION SET CURRENT_SCHEMA` changes name resolution, not privileges | catalog only |

For MySQL and Oracle the scripts show, in comments, what a second connection as `t_sec_app`
would get (`ERROR 1143` / `ORA-00942`).

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Role | `CREATE ROLE r NOLOGIN` | `CREATE ROLE r` | `CREATE ROLE r` | `CREATE ROLE r` |
| User | `CREATE ROLE u LOGIN PASSWORD '...'` | `CREATE USER 'u'@'%' IDENTIFIED BY '...'` | `CREATE USER u IDENTIFIED BY pw` + `GRANT CREATE SESSION` | `CREATE LOGIN` + `CREATE USER u FOR LOGIN` (or `WITHOUT LOGIN`) |
| Role to user | `GRANT r TO u` | `GRANT r TO u` + `SET DEFAULT ROLE ALL TO u` | `GRANT r TO u` | `ALTER ROLE r ADD MEMBER u` |
| Re-runnable drop | `DROP OWNED BY r; DROP ROLE IF EXISTS r` | `DROP USER IF EXISTS`, `DROP ROLE IF EXISTS` | `DROP USER IF EXISTS u CASCADE` (23ai) | `DROP USER IF EXISTS` |
| Column SELECT | `GRANT SELECT (a, b) ON t TO r` | `GRANT SELECT (a, b) ON t TO r` | not supported (ORA-00969): grant a view | `GRANT SELECT ON t (a, b) TO r` |
| Column UPDATE | `GRANT UPDATE (c) ON t TO r` | `GRANT UPDATE (c) ON t TO r` | `GRANT UPDATE (c) ON t TO r` | `GRANT UPDATE ON t (c) TO r` |
| Whole schema | `GRANT SELECT ON ALL TABLES IN SCHEMA s` (existing tables only) + `ALTER DEFAULT PRIVILEGES` | `GRANT SELECT ON db.*` | `GRANT SELECT ANY TABLE ON SCHEMA s` (23ai, future tables too) | `GRANT SELECT ON SCHEMA::s` |
| Explicit deny | no (privileges only add up) | no | no | `DENY`, which beats a `GRANT` (one old exception: a column `GRANT` beats a table `DENY`) |
| Test a privilege | `has_table_privilege`, `has_column_privilege` | `SHOW GRANTS FOR u USING r` | `DBA_TAB_PRIVS`, `DBA_COL_PRIVS` | `HAS_PERMS_BY_NAME` under `EXECUTE AS` |
| Grants catalog | `information_schema.role_table_grants`, `pg_class.relacl` | `information_schema.table_privileges`, `column_privileges` | `USER_TAB_PRIVS_MADE`, `USER_COL_PRIVS_MADE` | `sys.database_permissions` |

### Row-level security

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Feature | `ALTER TABLE t ENABLE ROW LEVEL SECURITY` + `CREATE POLICY` | none | Virtual Private Database: `DBMS_RLS.ADD_POLICY` | `CREATE SECURITY POLICY` (2016+) |
| Rule written as | `USING (owner_role = current_user)` | a view `SQL SECURITY DEFINER ... WHERE owner = SUBSTRING_INDEX(USER(), '@', 1)` | a PL/SQL function that returns a predicate string | an inline table-valued function used as a predicate |
| Who the user is | `current_user` | `USER()` (inside a definer view `CURRENT_USER()` is the definer) | the session user; `SYS_CONTEXT('USERENV', 'CLIENT_IDENTIFIER')` only in the app account's sessions | `USER_NAME()` or `SESSION_CONTEXT(N'key')` |
| Writes checked | `WITH CHECK (...)` | `WITH CHECK OPTION` on the view | `update_check => TRUE` (ORA-28115) | `ADD BLOCK PREDICATE ... AFTER INSERT` |
| Bypass | superusers and `BYPASSRLS` roles, always; the table owner, unless `FORCE ROW LEVEL SECURITY` | whoever has privileges on the base table | `SYS` and `EXEMPT ACCESS POLICY` | nobody by default; the predicate decides (here it lets `dbo` see all) |

Who sets the user name matters more than the policy. `CLIENT_IDENTIFIER` in Oracle and
`SESSION_CONTEXT` in SQL Server hold whatever the session puts there, so a policy that trusts them
for every login lets Bob name himself Alice and read her rows. The Oracle script therefore trusts
the identifier only in sessions of the owner and of `t_sec_app`, and uses the login name for
everyone else (`policy_trusts_identifier`). In SQL Server set the key with `@read_only = 1`, so that
later code in the same session cannot change it.

Oracle note: the 23ai **SQL Firewall** (`DBMS_SQL_FIREWALL`) is a different tool. It learns the
statements an account normally runs and blocks or logs anything else, which protects against
SQL injection and stolen credentials. It does not filter rows. Oracle **Data Redaction**
masks column values instead of hiding them.

MySQL note: there is no row-level security. The script grants users nothing on
`project_notes` and `SELECT, INSERT` on a `SQL SECURITY DEFINER` view that filters by the
logged-in account, `WITH CHECK OPTION` so inserts must pass the filter too.

## The checked results and the overrides

[`expected.json`](expected.json) holds what all databases agree on: `roles_created`,
`role_membership`, `table_grants` and `column_grants`. The rest differs on purpose:

| File | Why |
|---|---|
| [`expected.postgresql.json`](expected.postgresql.json), [`expected.sqlserver.json`](expected.sqlserver.json) | only these two can switch accounts in one session: `privilege_tests`, `as_app_reads_allowed_columns`, `as_app_update_result`, and the row-level security results `rls_alice_sees`, `rls_bob_sees`, `rls_owner_sees_all` |
| [`expected.oracle.json`](expected.oracle.json) | no column `SELECT`, so the reader gets the view `v_employee_public` instead (`table_grants`, `column_grants` differ); the 23ai `schema_privileges` check; the VPD results, identical to PostgreSQL and SQL Server; `policy_trusts_identifier` |
| [`expected.mysql.json`](expected.mysql.json) | the definer view: `definer_view_as_login` (the runner logs in as `root`, so it sees only root's note), `definer_view_catalog`, `definer_view_grants` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/security DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/security                  # compare all four with the expected files
```

The scripts need an administrative account: a PostgreSQL superuser, MySQL `root`, an Oracle
user with the `DBA` role (or `CREATE USER`, `CREATE ROLE`, `DROP USER` and `EXECUTE` on
`DBMS_RLS`), and a SQL Server `db_owner`. They create accounts named `t_sec_...` with the
password `Lesson_Pass1` and remove them at the end.

## When to use it

- Always give applications their own account with only the privileges they use. Never let
  an application connect as the owner, `root`, `sa` or `SYSTEM`.
- Grant to roles, not to users: adding a person is then one `GRANT role`.
- Column privileges (or a view, in Oracle) for data most users must not see, such as salary.
- Row-level security for multi-tenant tables and "users see only their own rows" rules,
  so every query obeys the rule, including ad hoc ones. Keep the predicate simple and indexed:
  it runs on every query.

## Common mistakes

- MySQL: granting a role and forgetting `SET DEFAULT ROLE`. The role is not active at login
  and every query fails with "command denied".
- PostgreSQL: testing row-level security as the table owner or a superuser. They bypass the
  policy, so everything looks visible. Test with `SET ROLE` to an ordinary role.
  `FORCE ROW LEVEL SECURITY` makes the owner obey, but never a superuser.
- PostgreSQL: `GRANT SELECT ON ALL TABLES IN SCHEMA` covers only tables that exist now; add
  `ALTER DEFAULT PRIVILEGES` for future ones. Also forgetting `GRANT USAGE ON SCHEMA`.
- `SELECT *` with column privileges: it asks for every column and fails.
- SQL Server: a `DENY` on a role silently beats a `GRANT` the user has from another role.
- Oracle: expecting column-level `SELECT`; use a view. And `ORA-00942` for a table you may
  not see is deliberate: Oracle does not reveal that it exists.
- MySQL definer views: filtering on `CURRENT_USER()` inside the view, which returns the
  definer, so every user sees the definer's rows. Use `USER()`.
- Granting `ANY` system privileges (`SELECT ANY TABLE`, `db_datareader` on everything,
  `*.*`) for convenience. That is the opposite of least privilege.
- Leaving test accounts behind: accounts are server-wide and outlive the schema.
