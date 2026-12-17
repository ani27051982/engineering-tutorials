-- Security: roles, users, GRANT/REVOKE, column privileges, row-level security (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/security DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema, as a
-- superuser (the script creates roles and switches to them with SET ROLE).
--
-- In PostgreSQL a "user" is simply a role WITH LOGIN; privileges are granted to roles, and
-- roles are granted to other roles. Roles belong to the whole server (cluster), not to one
-- database, so every role here starts with t_sec_ and the script removes them first and
-- again at the end, which keeps it re-runnable on a shared server.

-- 0. Clean up roles left by an earlier, interrupted run. DROP OWNED BY revokes everything
--    the role was granted in this database (and drops what it owns), then DROP ROLE works.
DO $$
DECLARE
    r TEXT;
BEGIN
    FOR r IN SELECT rolname FROM pg_roles WHERE rolname LIKE 't\_sec\_%' LOOP
        EXECUTE format('DROP OWNED BY %I', r);
        EXECUTE format('DROP ROLE %I', r);
    END LOOP;
END
$$;

-- 1. Group roles hold privileges (NOLOGIN); login roles (users) get privileges only by
--    membership. Least privilege: the application logs in as t_sec_app, never as the
--    owner or a superuser, and gets exactly the roles it needs.
CREATE ROLE t_sec_reader NOLOGIN;
CREATE ROLE t_sec_writer NOLOGIN;
CREATE ROLE t_sec_app   LOGIN PASSWORD 'Lesson_Pass1';
CREATE ROLE t_sec_alice LOGIN PASSWORD 'Lesson_Pass1';
CREATE ROLE t_sec_bob   LOGIN PASSWORD 'Lesson_Pass1';

GRANT t_sec_reader TO t_sec_app;
GRANT t_sec_writer TO t_sec_app;
GRANT t_sec_reader TO t_sec_alice;
GRANT t_sec_reader TO t_sec_bob;

-- check: roles_created
SELECT rolname AS name, CASE WHEN rolcanlogin THEN 'user' ELSE 'role' END AS kind
FROM pg_roles
WHERE rolname LIKE 't\_sec\_%'
ORDER BY rolname;

-- check: role_membership
SELECT m.rolname AS member, r.rolname AS granted_role
FROM pg_auth_members am
JOIN pg_roles r ON r.oid = am.roleid
JOIN pg_roles m ON m.oid = am.member
WHERE m.rolname LIKE 't\_sec\_%'
ORDER BY member, granted_role;

-- 2. Objects live in a schema owned by a role. To touch a table a role needs USAGE on the
--    schema AND a privilege on the table. (The schema name is only known at run time, so
--    the GRANT is built with format(); %I quotes it as an identifier.)
DO $$
BEGIN
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO t_sec_reader, t_sec_writer', current_schema());
END
$$;

-- Table-level and COLUMN-level privileges: the reader may see employees, but not salary
-- or email.
GRANT SELECT ON departments TO t_sec_reader;
GRANT SELECT (emp_id, first_name, last_name, dept_id) ON employees TO t_sec_reader;

-- The writer may read and add orders and change their status, nothing else. Revoke the
-- broad UPDATE and grant it on one column instead.
GRANT SELECT, INSERT, UPDATE ON orders TO t_sec_writer;
REVOKE UPDATE ON orders FROM t_sec_writer;
GRANT UPDATE (status) ON orders TO t_sec_writer;

-- check: table_grants
SELECT grantee, table_name, privilege_type
FROM information_schema.role_table_grants
WHERE table_schema = current_schema() AND grantee LIKE 't\_sec\_%'
ORDER BY grantee, table_name, privilege_type;

-- information_schema.column_privileges also repeats every table-level grant per column, so
-- the column-only grants are read from the ACL stored on each column (pg_attribute.attacl).
-- check: column_grants
SELECT pg_get_userbyid(acl.grantee) AS grantee, c.relname AS table_name,
       a.attname AS column_name, acl.privilege_type
FROM pg_attribute a
JOIN pg_class c ON c.oid = a.attrelid
CROSS JOIN LATERAL aclexplode(a.attacl) AS acl
WHERE c.relnamespace = current_schema()::regnamespace
  AND a.attacl IS NOT NULL
ORDER BY grantee, table_name, column_name, privilege_type;

-- has_*_privilege answers "could this role do X?" without switching to it.
-- check: privilege_tests
SELECT 1 AS test_no, 'employees.first_name SELECT' AS test,
       has_column_privilege('t_sec_app', 'employees', 'first_name', 'SELECT') AS allowed
UNION ALL SELECT 2, 'employees.salary SELECT',
       has_column_privilege('t_sec_app', 'employees', 'salary', 'SELECT')
UNION ALL SELECT 3, 'employees SELECT (every column)',
       has_table_privilege('t_sec_app', 'employees', 'SELECT')
UNION ALL SELECT 4, 'orders.status UPDATE',
       has_column_privilege('t_sec_app', 'orders', 'status', 'UPDATE')
UNION ALL SELECT 5, 'orders DELETE',
       has_table_privilege('t_sec_app', 'orders', 'DELETE')
ORDER BY test_no;

-- 3. Try it: SET ROLE makes this session act as t_sec_app (a superuser may switch to any
--    role; others only to roles they are members of). current_user changes, session_user
--    stays the login.
SET ROLE t_sec_app;

-- check: as_app_reads_allowed_columns
SELECT current_user AS acting_as, first_name, last_name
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
UPDATE orders SET order_date = DATE '2025-01-07' WHERE order_id = 20;

-- expect-error
DELETE FROM orders WHERE order_id = 24;

RESET ROLE;

-- check: as_app_update_result
SELECT order_id, status FROM orders WHERE order_id IN (20, 24) ORDER BY order_id;

-- 4. Row-level security (9.5+): a policy is a WHERE clause the database adds to every query
--    on the table. USING filters what is visible; WITH CHECK filters what may be written.
--    The table owner and superusers bypass policies (ALTER TABLE ... FORCE ROW LEVEL
--    SECURITY makes the owner obey them too).
CREATE TABLE project_notes (
    note_id    INTEGER     PRIMARY KEY,
    owner_role VARCHAR(30) NOT NULL,
    title      VARCHAR(50) NOT NULL
);

INSERT INTO project_notes VALUES (1, 't_sec_alice', 'Alice: roadmap');
INSERT INTO project_notes VALUES (2, 't_sec_alice', 'Alice: hiring plan');
INSERT INTO project_notes VALUES (3, 't_sec_bob',   'Bob: budget');
INSERT INTO project_notes VALUES (4, 't_sec_bob',   'Bob: vendor list');

GRANT SELECT, INSERT ON project_notes TO t_sec_reader;

ALTER TABLE project_notes ENABLE ROW LEVEL SECURITY;

CREATE POLICY notes_owner ON project_notes
    USING (owner_role = current_user)
    WITH CHECK (owner_role = current_user);

SET ROLE t_sec_alice;

-- check: rls_alice_sees
SELECT note_id, title FROM project_notes ORDER BY note_id;

-- Alice cannot write a row she would not be allowed to see.
-- expect-error
INSERT INTO project_notes VALUES (5, 't_sec_bob', 'Alice pretending to be Bob');

INSERT INTO project_notes VALUES (5, 't_sec_alice', 'Alice: retro notes');

RESET ROLE;
SET ROLE t_sec_bob;

-- check: rls_bob_sees
SELECT note_id, title FROM project_notes ORDER BY note_id;

RESET ROLE;

-- The owner (here the superuser running the lesson) sees everything.
-- check: rls_owner_sees_all
SELECT owner_role, COUNT(*) AS notes FROM project_notes GROUP BY owner_role ORDER BY owner_role;

-- show: policies
SELECT policyname, cmd, roles, qual, with_check
FROM pg_policies WHERE schemaname = current_schema();

-- Who owns what: every table has one owning role, which alone may ALTER or DROP it.
-- show: owners
SELECT tablename, tableowner FROM pg_tables WHERE schemaname = current_schema() ORDER BY tablename;

-- 5. Leave the server as it was: roles are server-wide and would outlive the lesson.
DO $$
DECLARE
    r TEXT;
BEGIN
    FOR r IN SELECT rolname FROM pg_roles WHERE rolname LIKE 't\_sec\_%' LOOP
        EXECUTE format('DROP OWNED BY %I', r);
        EXECUTE format('DROP ROLE %I', r);
    END LOOP;
END
$$;
