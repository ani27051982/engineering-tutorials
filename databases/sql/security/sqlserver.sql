-- Security: roles, users, GRANT/REVOKE/DENY, column permissions, row-level security
-- (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/security DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql, as a member of db_owner.
--
-- SQL Server separates two levels. A LOGIN belongs to the server instance (it is what you
-- authenticate with); a USER belongs to one database and is what permissions are granted to.
-- CREATE LOGIN app WITH PASSWORD = '...'; then, in each database, CREATE USER app FOR LOGIN
-- app. Logins are server-wide, so this lesson creates only database users WITHOUT LOGIN:
-- they live and die with the lesson's own database and can still be impersonated with
-- EXECUTE AS USER to test their permissions.

-- 1. Roles hold permissions; users get them by membership. Least privilege: the application
--    connects as t_sec_app, never as sa or a member of db_owner.
CREATE ROLE t_sec_reader;
CREATE ROLE t_sec_writer;
CREATE USER t_sec_app   WITHOUT LOGIN;
CREATE USER t_sec_alice WITHOUT LOGIN;
CREATE USER t_sec_bob   WITHOUT LOGIN;

ALTER ROLE t_sec_reader ADD MEMBER t_sec_app;
ALTER ROLE t_sec_writer ADD MEMBER t_sec_app;
ALTER ROLE t_sec_reader ADD MEMBER t_sec_alice;
ALTER ROLE t_sec_reader ADD MEMBER t_sec_bob;

-- check: roles_created
SELECT name, CASE type WHEN 'R' THEN 'role' ELSE 'user' END AS kind
FROM sys.database_principals
WHERE name LIKE 't[_]sec[_]%'
ORDER BY name;

-- check: role_membership
SELECT m.name AS member, r.name AS granted_role
FROM sys.database_role_members rm
JOIN sys.database_principals r ON r.principal_id = rm.role_principal_id
JOIN sys.database_principals m ON m.principal_id = rm.member_principal_id
WHERE m.name LIKE 't[_]sec[_]%'
ORDER BY member, granted_role;

-- 2. Objects live in a schema (dbo here) owned by a principal. Permissions can be granted
--    on one object, on a whole schema (GRANT SELECT ON SCHEMA::dbo TO ...) or on the
--    database. Table-level and COLUMN-level permissions: the reader may see employees,
--    but not salary or email.
GRANT SELECT ON departments TO t_sec_reader;
GRANT SELECT ON employees (emp_id, first_name, last_name, dept_id) TO t_sec_reader;

-- The writer may read and add orders and change their status, nothing else.
GRANT SELECT, INSERT, UPDATE ON orders TO t_sec_writer;
REVOKE UPDATE ON orders FROM t_sec_writer;
GRANT UPDATE ON orders (status) TO t_sec_writer;

-- sys.database_permissions: class 1 = object or column; minor_id 0 = the whole object,
-- otherwise the column id. state_desc is GRANT, DENY or GRANT_WITH_GRANT_OPTION.
-- check: table_grants
SELECT USER_NAME(p.grantee_principal_id) AS grantee, OBJECT_NAME(p.major_id) AS table_name,
       p.permission_name AS privilege_type
FROM sys.database_permissions p
WHERE p.class = 1 AND p.minor_id = 0 AND USER_NAME(p.grantee_principal_id) LIKE 't[_]sec[_]%'
ORDER BY grantee, table_name, privilege_type;

-- check: column_grants
SELECT USER_NAME(p.grantee_principal_id) AS grantee, OBJECT_NAME(p.major_id) AS table_name,
       COL_NAME(p.major_id, p.minor_id) AS column_name, p.permission_name AS privilege_type
FROM sys.database_permissions p
WHERE p.class = 1 AND p.minor_id > 0 AND USER_NAME(p.grantee_principal_id) LIKE 't[_]sec[_]%'
ORDER BY grantee, table_name, column_name, privilege_type;

-- 3. Try it: EXECUTE AS USER switches this session to the user's permissions until REVERT.
--    HAS_PERMS_BY_NAME answers "may I do X?" for the current (impersonated) user.
EXECUTE AS USER = 't_sec_app';

-- check: privilege_tests
SELECT 1 AS test_no, 'employees.first_name SELECT' AS test,
       HAS_PERMS_BY_NAME('dbo.employees', 'OBJECT', 'SELECT', 'first_name', 'COLUMN') AS allowed
UNION ALL SELECT 2, 'employees.salary SELECT',
       HAS_PERMS_BY_NAME('dbo.employees', 'OBJECT', 'SELECT', 'salary', 'COLUMN')
UNION ALL SELECT 3, 'employees SELECT (every column)',
       HAS_PERMS_BY_NAME('dbo.employees', 'OBJECT', 'SELECT')
UNION ALL SELECT 4, 'orders.status UPDATE',
       HAS_PERMS_BY_NAME('dbo.orders', 'OBJECT', 'UPDATE', 'status', 'COLUMN')
UNION ALL SELECT 5, 'orders DELETE',
       HAS_PERMS_BY_NAME('dbo.orders', 'OBJECT', 'DELETE')
ORDER BY test_no;

-- check: as_app_reads_allowed_columns
SELECT USER_NAME() AS acting_as, first_name, last_name
FROM employees
WHERE dept_id = 7
ORDER BY emp_id;

-- expect-error
SELECT first_name, salary FROM employees WHERE dept_id = 7;

-- SELECT * asks for every column, salary included.
-- expect-error
SELECT * FROM employees;

UPDATE orders SET status = 'delivered' WHERE order_id = 20;

-- expect-error
UPDATE orders SET order_date = '2025-01-07' WHERE order_id = 20;

-- expect-error
DELETE FROM orders WHERE order_id = 24;

REVERT;

-- check: as_app_update_result
SELECT order_id, status FROM orders WHERE order_id IN (20, 24) ORDER BY order_id;

-- DENY is SQL Server's third verb: an explicit "no" that beats any GRANT the user gets
-- through another role (REVOKE only removes a GRANT or DENY). One old exception: a GRANT on
-- a column beats a DENY on its table, so deny the columns too. Members of db_owner and
-- sysadmin are not checked at all.
DENY SELECT ON departments TO t_sec_bob;

EXECUTE AS USER = 't_sec_bob';
-- show: deny_beats_grant
SELECT HAS_PERMS_BY_NAME('dbo.departments', 'OBJECT', 'SELECT') AS bob_may_read_departments;
REVERT;

-- 4. Row-level security (2016+): an inline table-valued function decides per row whether it
--    is visible (FILTER predicate) or may be written (BLOCK predicate); a SECURITY POLICY
--    attaches it to the table. Unlike PostgreSQL there is no owner bypass: the predicate
--    itself lets dbo see everything. Keep the function in its own schema so ordinary
--    users cannot change it.
CREATE TABLE project_notes (
    note_id    INT         PRIMARY KEY,
    owner_role VARCHAR(30) NOT NULL,
    title      VARCHAR(50) NOT NULL
);

INSERT INTO project_notes VALUES (1, 't_sec_alice', 'Alice: roadmap');
INSERT INTO project_notes VALUES (2, 't_sec_alice', 'Alice: hiring plan');
INSERT INTO project_notes VALUES (3, 't_sec_bob',   'Bob: budget');
INSERT INTO project_notes VALUES (4, 't_sec_bob',   'Bob: vendor list');

GRANT SELECT, INSERT ON project_notes TO t_sec_reader;
GO

CREATE SCHEMA sec;
GO

CREATE FUNCTION sec.fn_note_owner(@owner_role AS VARCHAR(30))
RETURNS TABLE
WITH SCHEMABINDING
AS
RETURN SELECT 1 AS allowed
       WHERE @owner_role = USER_NAME() OR USER_NAME() = 'dbo';
GO

CREATE SECURITY POLICY sec.notes_policy
    ADD FILTER PREDICATE sec.fn_note_owner(owner_role) ON dbo.project_notes,
    ADD BLOCK PREDICATE sec.fn_note_owner(owner_role) ON dbo.project_notes AFTER INSERT
WITH (STATE = ON);
GO

EXECUTE AS USER = 't_sec_alice';

-- check: rls_alice_sees
SELECT note_id, title FROM project_notes ORDER BY note_id;

-- Alice cannot write a row she would not be allowed to see (the BLOCK predicate).
-- expect-error
INSERT INTO project_notes VALUES (5, 't_sec_bob', 'Alice pretending to be Bob');

INSERT INTO project_notes VALUES (5, 't_sec_alice', 'Alice: retro notes');

REVERT;
EXECUTE AS USER = 't_sec_bob';

-- check: rls_bob_sees
SELECT note_id, title FROM project_notes ORDER BY note_id;

REVERT;

-- dbo (the lesson runs as sa, which maps to dbo) passes the predicate's second test.
-- check: rls_owner_sees_all
SELECT owner_role, COUNT(*) AS notes FROM project_notes GROUP BY owner_role ORDER BY owner_role;

-- show: policies
SELECT p.name AS policy_name, pr.predicate_type_desc, pr.predicate_definition, p.is_enabled
FROM sys.security_policies p JOIN sys.security_predicates pr ON pr.object_id = p.object_id;

-- Who owns what: each schema has an owning principal.
-- show: owners
SELECT name AS schema_name, USER_NAME(principal_id) AS owner FROM sys.schemas
WHERE name IN ('dbo', 'sec');
