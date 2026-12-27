-- Stored procedures, functions, error handling and triggers (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/procedures DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- Code that lives in the database: a FUNCTION returns a value and is used inside SQL; a
-- PROCEDURE is CALLed, may change data and return result sets; a TRIGGER runs by itself
-- when rows change. The same small payroll example is built on all four databases.
-- Routine bodies contain ';', so the mysql client needs DELIMITER // ... DELIMITER ;.

-- Tables the code writes to.
CREATE TABLE salary_audit (
    audit_id   INT AUTO_INCREMENT PRIMARY KEY,
    emp_id     INT           NOT NULL,
    old_salary DECIMAL(10,2) NOT NULL,
    new_salary DECIMAL(10,2) NOT NULL,
    changed_by VARCHAR(128)  NOT NULL,
    changed_at DATETIME      NOT NULL
);

-- MySQL has no statement-level triggers, so nothing will ever write here (see section 6).
CREATE TABLE statement_log (
    log_id       INT AUTO_INCREMENT PRIMARY KEY,
    event        VARCHAR(10) NOT NULL,
    rows_changed INT         NOT NULL
);

CREATE TABLE error_log (
    proc_name VARCHAR(30)  NOT NULL,
    emp_id    INT          NOT NULL,
    message   VARCHAR(200) NOT NULL
);

-- 1. A scalar function. With binary logging on (the default), MySQL refuses to create a
--    function unless it declares DETERMINISTIC, NO SQL or READS SQL DATA (or the server
--    sets log_bin_trust_function_creators): the declaration tells replication it is safe.
DELIMITER //
CREATE FUNCTION fn_order_total(p_order_id INT) RETURNS DECIMAL(12,2)
READS SQL DATA
BEGIN
    DECLARE v_total DECIMAL(12,2);
    SELECT COALESCE(SUM(quantity * unit_price), 0) INTO v_total
    FROM order_items
    WHERE order_id = p_order_id;
    RETURN v_total;
END //
DELIMITER ;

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

-- 2. MySQL has no table-valued functions. The usual substitute is a procedure whose last
--    statement is a SELECT: CALL returns its rows as a result set. The catch: a result
--    set cannot be joined or filtered in SQL (use a view or a derived table for that).
DELIMITER //
CREATE PROCEDURE dept_employees(IN p_dept_id INT)
BEGIN
    SELECT emp_id, first_name, salary
    FROM employees
    WHERE dept_id = p_dept_id
    ORDER BY emp_id;
END //
DELIMITER ;

-- check: dept_employees
CALL dept_employees(6);

-- 3. Triggers. MySQL triggers are always FOR EACH ROW, for one timing and one event each (no
--    "INSERT OR UPDATE", no "UPDATE OF salary"), and see OLD and NEW. Several triggers may
--    share a timing and event; FOLLOWS and PRECEDES set their order. An AFTER trigger for
--    auditing, which skips rows whose salary did not really change:
DELIMITER //
CREATE TRIGGER trg_salary_audit
AFTER UPDATE ON employees
FOR EACH ROW
BEGIN
    IF NOT (OLD.salary <=> NEW.salary) THEN   -- <=> is MySQL's NULL-safe equals
        INSERT INTO salary_audit (emp_id, old_salary, new_salary, changed_by, changed_at)
        VALUES (OLD.emp_id, OLD.salary, NEW.salary, CURRENT_USER(), NOW());
    END IF;
END //
DELIMITER ;

-- A BEFORE trigger runs before the row is written and may CHANGE it with SET NEW.col:
-- every email is stored in lower case, whatever the application sent. Two triggers,
-- because one trigger handles one event.
CREATE TRIGGER trg_email_lower_ins
BEFORE INSERT ON employees
FOR EACH ROW
SET NEW.email = LOWER(NEW.email);

CREATE TRIGGER trg_email_lower_upd
BEFORE UPDATE ON employees
FOR EACH ROW
SET NEW.email = LOWER(NEW.email);

-- 4. A procedure with IN and OUT parameters and its own error checks. SIGNAL raises an
--    error (SQLSTATE '45000' = "unhandled user-defined exception") and ends the call.
--    ROW_COUNT() is the number of rows the last statement changed.
DELIMITER //
CREATE PROCEDURE give_raise(IN p_emp_id INT, IN p_pct DECIMAL(5,2),
                            OUT p_new_salary DECIMAL(10,2))
BEGIN
    IF p_pct <= 0 OR p_pct > 20 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'raise must be between 0 and 20 percent';
    END IF;
    UPDATE employees
    SET salary = ROUND(salary * (1 + p_pct / 100), 2)
    WHERE emp_id = p_emp_id;
    IF ROW_COUNT() = 0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'employee not found';
    END IF;
    SELECT salary INTO p_new_salary FROM employees WHERE emp_id = p_emp_id;
END //
DELIMITER ;

-- OUT parameters are read through a user variable (@name lives for the connection).
CALL give_raise(9, 10, @new_salary);

-- check: call_with_out_parameter
SELECT @new_salary AS new_salary;

-- The checks inside the procedure stop bad calls.
-- expect-error
CALL give_raise(9, 50, @new_salary);
-- expect-error
CALL give_raise(999, 5, @new_salary);

-- 5. Catching errors: a handler. EXIT HANDLER FOR SQLEXCEPTION runs when any error is
--    raised in the block and then leaves the block (CONTINUE HANDLER would carry on).
--    GET DIAGNOSTICS reads the message and cuts it to the variable's size. Unlike PostgreSQL
--    there is no automatic savepoint: work done before the error stays unless you ROLLBACK
--    it yourself.
DELIMITER //
CREATE PROCEDURE safe_raise(IN p_emp_id INT, IN p_pct DECIMAL(5,2))
BEGIN
    DECLARE v_new DECIMAL(10,2);
    DECLARE v_msg VARCHAR(200);
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        GET DIAGNOSTICS CONDITION 1 v_msg = MESSAGE_TEXT;
        INSERT INTO error_log (proc_name, emp_id, message)
        VALUES ('safe_raise', p_emp_id, v_msg);
    END;
    CALL give_raise(p_emp_id, p_pct, v_new);
END //
DELIMITER ;

CALL safe_raise(12, 50);
CALL safe_raise(999, 5);

-- check: caught_errors
SELECT proc_name, emp_id, message FROM error_log ORDER BY emp_id;

-- 6. One UPDATE of four rows: the ROW trigger writes four audit rows. A statement-level
--    trigger is not possible in MySQL, so statement_log stays empty (on the other databases
--    it gets one row per UPDATE statement). Changing a job title changes no salary: no
--    audit row.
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

-- 8. The catalog: the routines you wrote (dept_employees is a PROCEDURE here) and the
--    triggers on employees.
-- check: routines
SELECT routine_name, routine_type
FROM information_schema.routines
WHERE routine_schema = DATABASE()
  AND routine_name IN ('fn_order_total', 'dept_employees', 'give_raise', 'safe_raise')
ORDER BY routine_name;

-- show: triggers
SELECT trigger_name, action_timing, event_manipulation, action_orientation
FROM information_schema.triggers
WHERE trigger_schema = DATABASE()
ORDER BY trigger_name;
