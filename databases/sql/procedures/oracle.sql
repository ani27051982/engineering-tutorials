-- Stored procedures, functions, error handling and triggers (Oracle, PL/SQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/procedures DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- Code that lives in the database: a FUNCTION returns a value (or, PIPELINED, a stream of
-- rows) and is used inside SQL; a PROCEDURE is called from PL/SQL and may change data; a
-- TRIGGER runs by itself when rows change. Every PL/SQL unit ends with a line holding only
-- "/", which tells SQL*Plus (and the lesson runner) that the block is complete.

-- Tables the code writes to. proc_output stands in for SQL*Plus bind variables
-- (VARIABLE x NUMBER / PRINT x) so the OUT parameter can be checked with a query.
CREATE TABLE salary_audit (
    audit_id   NUMBER(10) GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    emp_id     NUMBER(10)    NOT NULL,
    old_salary NUMBER(10,2)  NOT NULL,
    new_salary NUMBER(10,2)  NOT NULL,
    changed_by VARCHAR2(128) NOT NULL,
    changed_at TIMESTAMP     NOT NULL
);

CREATE TABLE statement_log (
    log_id       NUMBER(10) GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event        VARCHAR2(10) NOT NULL,
    rows_changed NUMBER(10)   NOT NULL
);

CREATE TABLE error_log (
    proc_name VARCHAR2(30)  NOT NULL,
    emp_id    NUMBER(10)    NOT NULL,
    message   VARCHAR2(200 CHAR) NOT NULL
);

CREATE TABLE proc_output (
    label VARCHAR2(30) NOT NULL,
    value NUMBER       NOT NULL
);

-- 1. A scalar function. SELECT ... INTO reads one value into a variable (it raises
--    NO_DATA_FOUND for zero rows, but SUM always returns one row).
CREATE OR REPLACE FUNCTION fn_order_total(p_order_id IN NUMBER) RETURN NUMBER
IS
    v_total NUMBER;
BEGIN
    SELECT COALESCE(SUM(quantity * unit_price), 0)
    INTO v_total
    FROM order_items
    WHERE order_id = p_order_id;
    RETURN v_total;
END fn_order_total;
/

-- check: order_totals
SELECT order_id, fn_order_total(order_id) AS total
FROM orders
WHERE order_id <= 5
ORDER BY order_id;

-- A function can be used anywhere an expression can, WHERE included (it then runs once
-- per row, with a SQL-to-PL/SQL context switch each time: fine here, slow on millions of
-- rows; a join would be set-based).
-- check: big_orders
SELECT order_id, fn_order_total(order_id) AS total
FROM orders
WHERE fn_order_total(order_id) >= 700
ORDER BY order_id;

-- 2. A table function. A PIPELINED function returns rows one by one (PIPE ROW) as the
--    query reads them; its row shape is a SQL object type and a collection of it.
--    (A SQL macro, SQL_MACRO(TABLE), is the newer alternative: it returns query text that
--    Oracle merges into the calling query.)
CREATE OR REPLACE TYPE t_emp_row AS OBJECT (
    emp_id     NUMBER(10),
    first_name VARCHAR2(50),
    salary     NUMBER(10,2)
);
/

CREATE OR REPLACE TYPE t_emp_tab AS TABLE OF t_emp_row;
/

CREATE OR REPLACE FUNCTION dept_employees(p_dept_id IN NUMBER) RETURN t_emp_tab PIPELINED
IS
BEGIN
    FOR r IN (SELECT emp_id, first_name, salary FROM employees WHERE dept_id = p_dept_id) LOOP
        PIPE ROW (t_emp_row(r.emp_id, r.first_name, r.salary));
    END LOOP;
    RETURN;
END dept_employees;
/

-- check: dept_employees
SELECT emp_id, first_name, salary FROM TABLE(dept_employees(6)) ORDER BY emp_id;

-- 3. Triggers. An AFTER ROW trigger for auditing: FOR EACH ROW fires once per changed row
--    and sees :OLD and :NEW (no colon inside WHEN). UPDATE OF salary limits it to
--    statements that set that column; WHEN skips rows whose value did not really change.
CREATE OR REPLACE TRIGGER trg_salary_audit
AFTER UPDATE OF salary ON employees
FOR EACH ROW
WHEN (OLD.salary <> NEW.salary)
BEGIN
    INSERT INTO salary_audit (emp_id, old_salary, new_salary, changed_by, changed_at)
    VALUES (:OLD.emp_id, :OLD.salary, :NEW.salary, USER, SYSTIMESTAMP);
END;
/

-- A STATEMENT trigger is the same without FOR EACH ROW: once per statement, but it cannot
-- see the rows. A COMPOUND trigger has both: count rows in the row section, write one log
-- row in the AFTER STATEMENT section. (It is also the standard fix for ORA-04091 "table is
-- mutating", because a row trigger may not query the table being changed.)
CREATE OR REPLACE TRIGGER trg_salary_statement
FOR UPDATE OF salary ON employees
COMPOUND TRIGGER
    v_changed PLS_INTEGER := 0;

    AFTER EACH ROW IS
    BEGIN
        IF :OLD.salary <> :NEW.salary THEN
            v_changed := v_changed + 1;
        END IF;
    END AFTER EACH ROW;

    AFTER STATEMENT IS
    BEGIN
        IF v_changed > 0 THEN
            INSERT INTO statement_log (event, rows_changed) VALUES ('UPDATE', v_changed);
        END IF;
    END AFTER STATEMENT;
END trg_salary_statement;
/

-- A BEFORE ROW trigger runs before the row is written and may CHANGE it through :NEW:
-- every email is stored in lower case, whatever the application sent.
CREATE OR REPLACE TRIGGER trg_email_lower
BEFORE INSERT OR UPDATE OF email ON employees
FOR EACH ROW
BEGIN
    :NEW.email := LOWER(:NEW.email);
END;
/

-- 4. A procedure with IN and OUT parameters and its own error checks.
--    RAISE_APPLICATION_ERROR(-20000..-20999, text) raises an ORA- error with your message.
--    RETURNING ... INTO fills the OUT parameter; SQL%ROWCOUNT counts the rows changed.
CREATE OR REPLACE PROCEDURE give_raise(
    p_emp_id     IN  NUMBER,
    p_pct        IN  NUMBER,
    p_new_salary OUT NUMBER
)
IS
BEGIN
    IF p_pct <= 0 OR p_pct > 20 THEN
        RAISE_APPLICATION_ERROR(-20001, 'raise must be between 0 and 20 percent');
    END IF;
    UPDATE employees
    SET salary = ROUND(salary * (1 + p_pct / 100), 2)
    WHERE emp_id = p_emp_id
    RETURNING salary INTO p_new_salary;
    IF SQL%ROWCOUNT = 0 THEN
        RAISE_APPLICATION_ERROR(-20002, 'employee not found');
    END IF;
END give_raise;
/

-- Calling it from an anonymous block (SQL*Plus also has EXEC give_raise(...), which is a
-- shorthand for BEGIN ... END;). The OUT value is stored so a query can check it.
DECLARE
    v_new NUMBER;
BEGIN
    give_raise(9, 10, v_new);
    INSERT INTO proc_output (label, value) VALUES ('give_raise', v_new);
    COMMIT;
END;
/

-- check: call_with_out_parameter
SELECT value AS new_salary FROM proc_output WHERE label = 'give_raise';

-- The checks inside the procedure stop bad calls (ORA-20001, ORA-20002). An unhandled
-- error rolls back everything the failed call did (statement-level atomicity).
-- expect-error
DECLARE
    v_new NUMBER;
BEGIN
    give_raise(9, 50, v_new);
END;
/
-- expect-error
DECLARE
    v_new NUMBER;
BEGIN
    give_raise(999, 5, v_new);
END;
/

-- 5. Catching errors: an EXCEPTION section. WHEN OTHERS catches everything; SQLERRM is
--    'ORA-20001: <message>', so the prefix is cut off. SQLERRM cannot be used inside a
--    SQL statement, hence the variable. Work done before the error is NOT undone by a
--    handled exception: ROLLBACK (or a SAVEPOINT) if it should be.
CREATE OR REPLACE PROCEDURE safe_raise(p_emp_id IN NUMBER, p_pct IN NUMBER)
IS
    v_new NUMBER;
    v_msg VARCHAR2(4000);
BEGIN
    give_raise(p_emp_id, p_pct, v_new);
EXCEPTION
    WHEN OTHERS THEN
        v_msg := SQLERRM;
        INSERT INTO error_log (proc_name, emp_id, message)
        VALUES ('safe_raise', p_emp_id, SUBSTR(v_msg, INSTR(v_msg, ': ') + 2, 200));
END safe_raise;
/

BEGIN
    safe_raise(12, 50);
    safe_raise(999, 5);
    COMMIT;
END;
/

-- check: caught_errors
SELECT proc_name, emp_id, message FROM error_log ORDER BY emp_id;

-- The handler must not fail itself. error_log.message holds 200 characters, so a longer
-- message is cut before it is stored. A trigger with a 250-character error shows it.
CREATE OR REPLACE TRIGGER trg_long_error
BEFORE UPDATE ON employees
FOR EACH ROW
WHEN (OLD.emp_id = 3)
BEGIN
    RAISE_APPLICATION_ERROR(-20003, RPAD('é', 250, 'é'));
END;
/

BEGIN
    safe_raise(3, 5);
    COMMIT;
END;
/

DROP TRIGGER trg_long_error;

-- check: long_error_is_cut
SELECT emp_id, LENGTH(message) AS stored_characters FROM error_log WHERE emp_id = 3;

-- 6. One UPDATE of four rows: the ROW trigger writes four audit rows, the compound
--    trigger one log row. Changing a job title sets no salary: neither trigger fires.
UPDATE employees SET salary = salary + 1000 WHERE dept_id = 7;
UPDATE employees SET job_title = 'Senior Engineer' WHERE emp_id = 9;
COMMIT;

-- check: salary_audit
SELECT emp_id, old_salary, new_salary
FROM salary_audit
ORDER BY emp_id, old_salary;

-- check: statement_log
SELECT event, rows_changed FROM statement_log ORDER BY log_id;

-- Who and when are recorded too (they vary, so they are shown, not checked).
-- show: audit_who_when
SELECT emp_id, changed_by, changed_at FROM salary_audit ORDER BY audit_id;

-- 7. The BEFORE trigger at work: mixed-case email in, lower case stored.
INSERT INTO employees (emp_id, first_name, last_name, email, dept_id, manager_id,
                       job_title, salary, hire_date)
VALUES (21, 'Zoe', 'Park', 'Zoe.Park@Example.COM', 6, 5, 'Engineer', 90000, DATE '2025-03-03');
COMMIT;

-- check: before_trigger
SELECT emp_id, email FROM employees WHERE emp_id = 21;

-- An UPDATE of the email goes through a trigger too.
UPDATE employees SET email = 'Zoe.NEW@Example.COM' WHERE emp_id = 21;

-- check: before_trigger_update
SELECT emp_id, email FROM employees WHERE emp_id = 21;

-- 8. The catalog: the routines you wrote and the triggers on employees. A unit that failed
--    to compile still exists, with STATUS = 'INVALID' (USER_ERRORS says why).
-- check: routines
SELECT LOWER(object_name) AS routine_name, object_type AS routine_type
FROM user_objects
WHERE object_type IN ('FUNCTION', 'PROCEDURE')
  AND object_name IN ('FN_ORDER_TOTAL', 'DEPT_EMPLOYEES', 'GIVE_RAISE', 'SAFE_RAISE')
ORDER BY 1;

-- show: triggers
SELECT trigger_name, trigger_type, triggering_event, status
FROM user_triggers
WHERE table_name = 'EMPLOYEES'
ORDER BY trigger_name;

-- show: invalid_objects
SELECT object_name, object_type, status FROM user_objects WHERE status <> 'VALID';
