-- Security: roles, users, GRANT/REVOKE, column privileges, row filtering without RLS (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/security DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql, as root.
--
-- A MySQL account is 'user'@'host': the same name from another host is another account.
-- Roles (8.0+) are named collections of privileges, granted to accounts. Accounts and roles
-- belong to the whole server, so every name here starts with t_sec_, and the script drops
-- them first and again at the end, which keeps it re-runnable on a shared server.
-- In MySQL a schema IS a database (CREATE SCHEMA = CREATE DATABASE); unqualified names in
-- GRANT ... ON table refer to the current database.

-- 0. Clean up accounts and roles left by an earlier, interrupted run.
DROP USER IF EXISTS 't_sec_app'@'%', 't_sec_alice'@'%', 't_sec_bob'@'%';
DROP ROLE IF EXISTS 't_sec_reader', 't_sec_writer';

-- 1. Roles hold privileges; users get them by being granted the role. Least privilege: the
--    application logs in as t_sec_app, never as root.
--    GOTCHA: a granted role is NOT active at login until it is made a default role
--    (SET DEFAULT ROLE) or the session runs SET ROLE.
CREATE ROLE 't_sec_reader', 't_sec_writer';
CREATE USER 't_sec_app'@'%'   IDENTIFIED BY 'Lesson_Pass1';
CREATE USER 't_sec_alice'@'%' IDENTIFIED BY 'Lesson_Pass1';
CREATE USER 't_sec_bob'@'%'   IDENTIFIED BY 'Lesson_Pass1';

GRANT 't_sec_reader', 't_sec_writer' TO 't_sec_app'@'%';
GRANT 't_sec_reader' TO 't_sec_alice'@'%', 't_sec_bob'@'%';
SET DEFAULT ROLE ALL TO 't_sec_app'@'%', 't_sec_alice'@'%', 't_sec_bob'@'%';

-- A role is stored as a locked account without a password, so mysql.user lists both.
-- check: roles_created
SELECT user AS name, CASE WHEN account_locked = 'Y' THEN 'role' ELSE 'user' END AS kind
FROM mysql.user
WHERE user LIKE 't\_sec\_%'
ORDER BY user;

-- check: role_membership
SELECT to_user AS member, from_user AS granted_role
FROM mysql.role_edges
WHERE to_user LIKE 't\_sec\_%'
ORDER BY member, granted_role;

-- 2. Table-level and COLUMN-level privileges: the reader may see employees, but not salary
--    or email.
GRANT SELECT ON departments TO 't_sec_reader';
GRANT SELECT (emp_id, first_name, last_name, dept_id) ON employees TO 't_sec_reader';

-- The writer may read and add orders and change their status, nothing else.
GRANT SELECT, INSERT, UPDATE ON orders TO 't_sec_writer';
REVOKE UPDATE ON orders FROM 't_sec_writer';
GRANT UPDATE (status) ON orders TO 't_sec_writer';

-- information_schema names a grantee as the account string "'t_sec_reader'@'%'"; the
-- expression keeps just the name.
-- check: table_grants
SELECT SUBSTRING_INDEX(REPLACE(grantee, '''', ''), '@', 1) AS grantee,
       table_name, privilege_type
FROM information_schema.table_privileges
WHERE table_schema = DATABASE() AND grantee LIKE '''t\_sec\_%'
ORDER BY grantee, table_name, privilege_type;

-- check: column_grants
SELECT SUBSTRING_INDEX(REPLACE(grantee, '''', ''), '@', 1) AS grantee,
       table_name, column_name, privilege_type
FROM information_schema.column_privileges
WHERE table_schema = DATABASE() AND grantee LIKE '''t\_sec\_%'
ORDER BY grantee, table_name, column_name, privilege_type;

-- What the application account can do, roles expanded (USING lists the roles to include).
-- show: show_grants
SHOW GRANTS FOR 't_sec_app'@'%' USING 't_sec_reader', 't_sec_writer';

-- 3. Trying it out needs a second connection logged in as t_sec_app: MySQL has no
--    EXECUTE AS or SET ROLE to another account (SET ROLE only switches between roles
--    granted to the CURRENT account). From a shell:
--      mysql -u t_sec_app -pLesson_Pass1 t_sql_security
--      SELECT first_name FROM employees;        -- works
--      SELECT salary FROM employees;            -- ERROR 1143 SELECT command denied ... column 'salary'
--      DELETE FROM orders WHERE order_id = 24;  -- ERROR 1142 DELETE command denied
--    The lesson runner connects as root only, so here the grants are checked in the catalog.

-- 4. Row-level security does not exist in MySQL. The usual substitute: give users NO
--    privilege on the table, only on a view that filters by the connected account, and
--    make the view run with its creator's rights (SQL SECURITY DEFINER), so it can read
--    the table the caller cannot. Inside such a view CURRENT_USER() is the DEFINER, so the
--    filter must use USER(), the account that actually logged in ('t_sec_alice@host').
CREATE TABLE project_notes (
    note_id    INT         PRIMARY KEY,
    owner_role VARCHAR(30) NOT NULL,
    title      VARCHAR(50) NOT NULL
);

INSERT INTO project_notes VALUES (1, 't_sec_alice', 'Alice: roadmap');
INSERT INTO project_notes VALUES (2, 't_sec_alice', 'Alice: hiring plan');
INSERT INTO project_notes VALUES (3, 't_sec_bob',   'Bob: budget');
INSERT INTO project_notes VALUES (4, 't_sec_bob',   'Bob: vendor list');
-- The runner logs in as root, so one note belongs to root to show the filter at work.
INSERT INTO project_notes VALUES (9, 'root',        'Root: server notes');

CREATE SQL SECURITY DEFINER VIEW v_my_notes AS
SELECT note_id, owner_role, title
FROM project_notes
WHERE owner_role = SUBSTRING_INDEX(USER(), '@', 1)
WITH CHECK OPTION;

GRANT SELECT, INSERT ON v_my_notes TO 't_sec_reader';

-- Connected as root, the view shows root's note only (as t_sec_alice it would show her two
-- notes; WITH CHECK OPTION stops her inserting a note for Bob through it).
-- check: definer_view_as_login
SELECT note_id, title FROM v_my_notes ORDER BY note_id;

-- expect-error
INSERT INTO v_my_notes VALUES (5, 't_sec_bob', 'Root pretending to be Bob');

-- check: definer_view_catalog
SELECT table_name, security_type, check_option
FROM information_schema.views
WHERE table_schema = DATABASE()
ORDER BY table_name;

-- The reader has the view, not the table.
-- check: definer_view_grants
SELECT SUBSTRING_INDEX(REPLACE(grantee, '''', ''), '@', 1) AS grantee, table_name, privilege_type
FROM information_schema.table_privileges
WHERE table_schema = DATABASE() AND table_name IN ('project_notes', 'v_my_notes')
ORDER BY grantee, table_name, privilege_type;

-- 5. Leave the server as it was: accounts and roles are server-wide.
DROP USER IF EXISTS 't_sec_app'@'%', 't_sec_alice'@'%', 't_sec_bob'@'%';
DROP ROLE IF EXISTS 't_sec_reader', 't_sec_writer';
