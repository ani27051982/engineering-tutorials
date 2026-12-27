-- Stored procedures, functions, error handling and triggers (PostgreSQL, PL/pgSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/procedures DB=postgresql   (from databases/)
-- By hand: psql -f ../seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- Code that lives in the database: a FUNCTION returns a value (or a set of rows) and is used
-- inside SQL; a PROCEDURE is CALLed, may change data and manage transactions; a TRIGGER runs
-- by itself when rows change. The same small payroll example is built on all four databases.

-- Tables the code writes to.
CREATE TABLE salary_audit (
    audit_id   INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    emp_id     INTEGER       NOT NULL,
    old_salary NUMERIC(10,2) NOT NULL,
    new_salary NUMERIC(10,2) NOT NULL,
    changed_by VARCHAR(128)  NOT NULL,
    changed_at TIMESTAMP     NOT NULL
);

CREATE TABLE statement_log (
    log_id       INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event        VARCHAR(10) NOT NULL,
    rows_changed INTEGER     NOT NULL
);

CREATE TABLE error_log (
    proc_name VARCHAR(30)  NOT NULL,
    emp_id    INTEGER      NOT NULL,
    message   VARCHAR(200) NOT NULL
);

-- 1. A scalar function. The planner can inline a LANGUAGE sql function whose body is one
--    expression, or one that returns a table (step 2). This one reads a table for one value,
--    so it is called once per row. STABLE promises the result does not change within one
--    statement (it only reads).
CREATE FUNCTION fn_order_total(p_order_id INTEGER) RETURNS NUMERIC
LANGUAGE sql STABLE
AS $$
    SELECT COALESCE(SUM(quantity * unit_price), 0)
    FROM order_items
    WHERE order_id = p_order_id
$$;

-- check: order_totals
SELECT order_id, fn_order_total(order_id) AS total
FROM orders
WHERE order_id <= 5
ORDER BY order_id;

-- A function can be used anywhere an expression can, WHERE included (it then runs once
-- per row: fine here, slow on millions of rows; a join would be set-based).
-- check: big_orders
SELECT order_id, fn_order_total(order_id) AS total
FROM orders
WHERE fn_order_total(order_id) >= 700
ORDER BY order_id;

-- 2. A set-returning (table) function: RETURNS TABLE, used in FROM like a table with
--    parameters.
CREATE FUNCTION dept_employees(p_dept_id INTEGER)
RETURNS TABLE (emp_id INTEGER, first_name VARCHAR, salary NUMERIC)
LANGUAGE sql STABLE
AS $$
    SELECT e.emp_id, e.first_name, e.salary
    FROM employees e
    WHERE e.dept_id = p_dept_id
$$;

-- check: dept_employees
SELECT emp_id, first_name, salary FROM dept_employees(6) ORDER BY emp_id;

-- 3. Triggers. An AFTER ROW trigger for auditing: it fires once per changed row, after
--    the change, and sees OLD and NEW. In PostgreSQL the trigger body is a function
--    RETURNS trigger; the WHEN clause skips rows whose salary did not really change.
CREATE FUNCTION trg_salary_audit_fn() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    INSERT INTO salary_audit (emp_id, old_salary, new_salary, changed_by, changed_at)
    VALUES (OLD.emp_id, OLD.salary, NEW.salary, current_user, now());
    RETURN NULL;   -- the return value of an AFTER trigger is ignored
END
$$;

CREATE TRIGGER trg_salary_audit
AFTER UPDATE OF salary ON employees
FOR EACH ROW
WHEN (OLD.salary IS DISTINCT FROM NEW.salary)
EXECUTE FUNCTION trg_salary_audit_fn();

-- A STATEMENT trigger fires once per UPDATE statement, however many rows it touched.
-- Transition tables (REFERENCING OLD/NEW TABLE, PostgreSQL 10+) let it see all the rows
-- at once, like SQL Server's deleted/inserted. Statements that changed no salary are skipped.
CREATE FUNCTION trg_salary_statement_fn() RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    v_changed INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_changed
    FROM new_rows n JOIN old_rows o ON o.emp_id = n.emp_id
    WHERE n.salary IS DISTINCT FROM o.salary;
    IF v_changed > 0 THEN
        INSERT INTO statement_log (event, rows_changed) VALUES (TG_OP, v_changed);
    END IF;
    RETURN NULL;
END
$$;

-- (A trigger with transition tables cannot also have a column list: no "UPDATE OF salary".)
CREATE TRIGGER trg_salary_statement
AFTER UPDATE ON employees
REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
FOR EACH STATEMENT
EXECUTE FUNCTION trg_salary_statement_fn();

-- A BEFORE ROW trigger runs before the row is written and may CHANGE it: here every email
-- is stored in lower case, whatever the application sent. Returning NULL would skip the row.
CREATE FUNCTION trg_email_lower_fn() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.email := LOWER(NEW.email);
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_email_lower
BEFORE INSERT OR UPDATE OF email ON employees
FOR EACH ROW
EXECUTE FUNCTION trg_email_lower_fn();

-- 4. A procedure with IN and OUT parameters and its own error checks. RAISE EXCEPTION
--    aborts the call and rolls back what it did (SQLSTATE P0001 unless USING ERRCODE).
--    UPDATE ... RETURNING ... INTO fills the OUT parameter; FOUND says whether a row matched.
CREATE PROCEDURE give_raise(p_emp_id INTEGER, p_pct NUMERIC, OUT p_new_salary NUMERIC)
LANGUAGE plpgsql
AS $$
BEGIN
    IF p_pct <= 0 OR p_pct > 20 THEN
        RAISE EXCEPTION 'raise must be between 0 and 20 percent';
    END IF;
    UPDATE employees
    SET salary = ROUND(salary * (1 + p_pct / 100), 2)
    WHERE emp_id = p_emp_id
    RETURNING salary INTO p_new_salary;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'employee not found' USING ERRCODE = 'no_data_found';
    END IF;
END
$$;

-- CALL returns the OUT parameters as a row (pass NULL in their place, PostgreSQL 14+).
-- check: call_with_out_parameter
CALL give_raise(9, 10, NULL);

-- The checks inside the procedure stop bad calls.
-- expect-error
CALL give_raise(9, 50, NULL);
-- expect-error
CALL give_raise(999, 5, NULL);

-- 5. Catching errors: an EXCEPTION block. It runs as a savepoint, so the failed work is
--    rolled back and the handler's INSERT survives. SQLERRM holds the message.
CREATE PROCEDURE safe_raise(p_emp_id INTEGER, p_pct NUMERIC)
LANGUAGE plpgsql
AS $$
DECLARE
    v_new NUMERIC;
BEGIN
    CALL give_raise(p_emp_id, p_pct, v_new);
EXCEPTION
    WHEN OTHERS THEN
        INSERT INTO error_log (proc_name, emp_id, message)
        VALUES ('safe_raise', p_emp_id, LEFT(SQLERRM, 200));
END
$$;

CALL safe_raise(12, 50);
CALL safe_raise(999, 5);

-- check: caught_errors
SELECT proc_name, emp_id, message FROM error_log ORDER BY emp_id;

-- The handler must not fail itself. error_log.message holds 200 characters, so a longer
-- message is cut before it is stored. A trigger with a 250-character error shows it.
CREATE FUNCTION trg_long_error_fn() RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION '%', REPEAT('é', 250);
END
$$;

CREATE TRIGGER trg_long_error
BEFORE UPDATE ON employees
FOR EACH ROW
WHEN (OLD.emp_id = 3)
EXECUTE FUNCTION trg_long_error_fn();

CALL safe_raise(3, 5);
DROP TRIGGER trg_long_error ON employees;

-- check: long_error_is_cut
SELECT emp_id, LENGTH(message) AS stored_characters FROM error_log WHERE emp_id = 3;

-- 6. One UPDATE of four rows: the ROW trigger writes four audit rows, the STATEMENT
--    trigger one log row. Changing a job title changes no salary: no audit row.
UPDATE employees SET salary = salary + 1000 WHERE dept_id = 7;
UPDATE employees SET job_title = 'Senior Engineer' WHERE emp_id = 9;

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

-- check: before_trigger
SELECT emp_id, email FROM employees WHERE emp_id = 21;

-- An UPDATE of the email goes through a trigger too.
UPDATE employees SET email = 'Zoe.NEW@Example.COM' WHERE emp_id = 21;

-- check: before_trigger_update
SELECT emp_id, email FROM employees WHERE emp_id = 21;

-- 8. The catalog: the routines you wrote (trigger functions are functions too, filtered
--    out here) and the triggers on employees.
-- check: routines
SELECT routine_name, routine_type
FROM information_schema.routines
WHERE routine_schema = current_schema()
  AND routine_name IN ('fn_order_total', 'dept_employees', 'give_raise', 'safe_raise')
ORDER BY routine_name;

-- show: triggers
SELECT trigger_name, action_timing, event_manipulation, action_orientation
FROM information_schema.triggers
WHERE trigger_schema = current_schema()
ORDER BY trigger_name, event_manipulation;
