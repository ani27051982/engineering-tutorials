-- Security: roles, users, GRANT/REVOKE, schemas, Virtual Private Database (Oracle 23ai)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/security DB=oracle   (from databases/)
-- By hand: sqlplus lesson_user/pw@//localhost:1521/FREEPDB1 @oracle.sql (seed first).
--          The lesson user needs CREATE USER, CREATE ROLE, DROP USER, GRANT ANY ROLE
--          and EXECUTE on DBMS_RLS (the runner's lesson user has the DBA role).
--
-- In Oracle a user IS a schema: every table belongs to the user that created it, and
-- "schema" is just the set of objects a user owns. Users and roles live in the pluggable
-- database (FREEPDB1 here), not in the whole container, but they are shared by every
-- lesson in that PDB, so every name starts with t_sec_ and the script drops them first and
-- again at the end. 23ai added DROP USER/ROLE IF EXISTS, which keeps this re-runnable.

-- 0. Clean up users and roles left by an earlier, interrupted run.
DROP USER IF EXISTS t_sec_app CASCADE;
DROP USER IF EXISTS t_sec_alice CASCADE;
DROP USER IF EXISTS t_sec_bob CASCADE;
DROP ROLE IF EXISTS t_sec_reader;
DROP ROLE IF EXISTS t_sec_writer;

-- 1. Roles hold privileges; users get them by being granted the role. Least privilege: the
--    application connects as t_sec_app, which owns nothing and may only do its job.
--    A user cannot even log in without CREATE SESSION.
CREATE ROLE t_sec_reader;
CREATE ROLE t_sec_writer;
CREATE USER t_sec_app   IDENTIFIED BY Lesson_Pass1;
CREATE USER t_sec_alice IDENTIFIED BY Lesson_Pass1;
CREATE USER t_sec_bob   IDENTIFIED BY Lesson_Pass1;

GRANT CREATE SESSION TO t_sec_app, t_sec_alice, t_sec_bob;
GRANT t_sec_reader, t_sec_writer TO t_sec_app;
GRANT t_sec_reader TO t_sec_alice, t_sec_bob;

-- Names are stored in upper case; LOWER() makes the result match the other databases.
-- check: roles_created
SELECT LOWER(role) AS name, 'role' AS kind FROM dba_roles WHERE role LIKE 'T\_SEC\_%' ESCAPE '\'
UNION ALL
SELECT LOWER(username), 'user' FROM dba_users WHERE username LIKE 'T\_SEC\_%' ESCAPE '\'
ORDER BY name;

-- The creator of a role is granted it WITH ADMIN OPTION automatically, so filter by grantee.
-- check: role_membership
SELECT LOWER(grantee) AS member, LOWER(granted_role) AS granted_role
FROM dba_role_privs
WHERE grantee LIKE 'T\_SEC\_%' ESCAPE '\'
ORDER BY member, granted_role;

-- 2. Object privileges. Oracle has column-level INSERT, UPDATE and REFERENCES, but NOT
--    column-level SELECT.
-- expect-error
GRANT SELECT (emp_id, first_name, last_name, dept_id) ON employees TO t_sec_reader;

-- The Oracle way to hide columns: a view with only the allowed columns, granted instead
-- of the table (Data Redaction, a separate option, can also mask columns).
CREATE VIEW v_employee_public AS
SELECT emp_id, first_name, last_name, dept_id FROM employees;

GRANT SELECT ON departments TO t_sec_reader;
GRANT SELECT ON v_employee_public TO t_sec_reader;

-- The writer may read and add orders and change their status, nothing else.
GRANT SELECT, INSERT, UPDATE ON orders TO t_sec_writer;
REVOKE UPDATE ON orders FROM t_sec_writer;
GRANT UPDATE (status) ON orders TO t_sec_writer;

-- check: table_grants
SELECT LOWER(grantee) AS grantee, LOWER(table_name) AS table_name, privilege AS privilege_type
FROM user_tab_privs_made
WHERE grantee LIKE 'T\_SEC\_%' ESCAPE '\'
ORDER BY grantee, table_name, privilege_type;

-- check: column_grants
SELECT LOWER(grantee) AS grantee, LOWER(table_name) AS table_name,
       LOWER(column_name) AS column_name, privilege AS privilege_type
FROM user_col_privs_made
WHERE grantee LIKE 'T\_SEC\_%' ESCAPE '\'
ORDER BY grantee, table_name, column_name, privilege_type;

-- 23ai schema privileges: one grant covers every table in a schema, including tables
-- created later (before 23ai the choice was per-table grants or the far too wide
-- SELECT ANY TABLE). The schema name is this lesson user, so the grant is built with USER.
BEGIN
    EXECUTE IMMEDIATE 'GRANT SELECT ANY TABLE ON SCHEMA ' || USER || ' TO t_sec_reader';
END;
/

-- check: schema_privileges
SELECT LOWER(grantee) AS grantee, privilege
FROM dba_schema_privs
WHERE grantee LIKE 'T\_SEC\_%' ESCAPE '\' AND schema = USER
ORDER BY grantee, privilege;

-- That was only a demonstration; take it back, least privilege again.
BEGIN
    EXECUTE IMMEDIATE 'REVOKE SELECT ANY TABLE ON SCHEMA ' || USER || ' FROM t_sec_reader';
END;
/

-- 3. Trying it out needs a second connection as t_sec_app: Oracle cannot switch the
--    current user inside a session (ALTER SESSION SET CURRENT_SCHEMA only changes how
--    unqualified names resolve, never the privileges). From a shell:
--      sqlplus t_sec_app/Lesson_Pass1@//localhost:1521/FREEPDB1
--      SELECT first_name FROM t_sql_security.v_employee_public;      -- works
--      SELECT salary FROM t_sql_security.employees;                  -- ORA-00942
--      DELETE FROM t_sql_security.orders WHERE order_id = 24;        -- ORA-41900
--    (ORA-41900 "missing DELETE privilege" is the 26ai message; older versions say
--    ORA-01031.) ORA-00942 "table or view does not exist" is deliberate: Oracle does not
--    admit that a table you may not see exists. The runner connects as the lesson user only.

-- 4. Row-level security: Virtual Private Database (DBMS_RLS). A policy function returns a
--    predicate string that Oracle appends to every statement on the table. Here the
--    application tells the database who the end user is with a client identifier, the
--    common pattern for apps that share one database account.
CREATE TABLE project_notes (
    note_id    NUMBER(10)   PRIMARY KEY,
    owner_role VARCHAR2(30) NOT NULL,
    title      VARCHAR2(50) NOT NULL
);

INSERT INTO project_notes VALUES (1, 't_sec_alice', 'Alice: roadmap');
INSERT INTO project_notes VALUES (2, 't_sec_alice', 'Alice: hiring plan');
INSERT INTO project_notes VALUES (3, 't_sec_bob',   'Bob: budget');
INSERT INTO project_notes VALUES (4, 't_sec_bob',   'Bob: vendor list');
COMMIT;

GRANT SELECT, INSERT ON project_notes TO t_sec_reader;

-- The owner with no client identifier sees everything. The identifier counts only in a
-- session of the owner or of the app account, because every session can set it to any name
-- with DBMS_SESSION.SET_IDENTIFIER. Everyone else sees the rows of the account they logged
-- in with, so Bob, logged in as t_sec_bob, cannot claim to be Alice.
CREATE OR REPLACE FUNCTION notes_policy (
    p_schema IN VARCHAR2,
    p_object IN VARCHAR2
) RETURN VARCHAR2
AS
BEGIN
    IF SYS_CONTEXT('USERENV', 'SESSION_USER') = p_schema
       AND SYS_CONTEXT('USERENV', 'CLIENT_IDENTIFIER') IS NULL THEN
        RETURN NULL;
    END IF;
    IF SYS_CONTEXT('USERENV', 'SESSION_USER') IN (p_schema, 'T_SEC_APP') THEN
        RETURN 'owner_role = SYS_CONTEXT(''USERENV'', ''CLIENT_IDENTIFIER'')';
    END IF;
    RETURN 'owner_role = LOWER(SYS_CONTEXT(''USERENV'', ''SESSION_USER''))';
END;
/

-- update_check => TRUE is the WITH CHECK half: inserted and updated rows must also pass.
BEGIN
    DBMS_RLS.ADD_POLICY(
        object_schema   => USER,
        object_name     => 'PROJECT_NOTES',
        policy_name     => 'NOTES_OWNER',
        function_schema => USER,
        policy_function => 'NOTES_POLICY',
        statement_types => 'SELECT, INSERT, UPDATE, DELETE',
        update_check    => TRUE);
END;
/

BEGIN
    DBMS_SESSION.SET_IDENTIFIER('t_sec_alice');
END;
/

-- check: rls_alice_sees
SELECT note_id, title FROM project_notes ORDER BY note_id;

-- Alice cannot write a row she would not be allowed to see (ORA-28115).
-- expect-error
INSERT INTO project_notes VALUES (5, 't_sec_bob', 'Alice pretending to be Bob');

INSERT INTO project_notes VALUES (5, 't_sec_alice', 'Alice: retro notes');
COMMIT;

BEGIN
    DBMS_SESSION.SET_IDENTIFIER('t_sec_bob');
END;
/

-- check: rls_bob_sees
SELECT note_id, title FROM project_notes ORDER BY note_id;

BEGIN
    DBMS_SESSION.CLEAR_IDENTIFIER;
END;
/

-- The owner with no identifier sees everything.
-- check: rls_owner_sees_all
SELECT owner_role, COUNT(*) AS notes FROM project_notes GROUP BY owner_role ORDER BY owner_role;

-- The predicate for a session that is neither the owner nor the app account must not
-- mention the client identifier: any session can set that to any value, so it proves nothing.
-- check: policy_trusts_identifier
SELECT CASE WHEN notes_policy('ANOTHER_OWNER', 'PROJECT_NOTES') LIKE '%CLIENT_IDENTIFIER%'
            THEN 'yes' ELSE 'no' END AS trusts_identifier
FROM dual;

-- show: policies
SELECT object_name, policy_name, function, sel, ins, upd, del, chk_option
FROM user_policies;

-- Who owns what: the owner is the schema the table was created in.
-- show: owners
SELECT owner, table_name FROM all_tables WHERE owner = USER ORDER BY table_name;

-- 5. Leave the PDB as it was: users and roles outlive the lesson schema.
DROP USER IF EXISTS t_sec_app CASCADE;
DROP USER IF EXISTS t_sec_alice CASCADE;
DROP USER IF EXISTS t_sec_bob CASCADE;
DROP ROLE IF EXISTS t_sec_reader;
DROP ROLE IF EXISTS t_sec_writer;
