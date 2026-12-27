-- PL/SQL basics: blocks, variables, control flow, cursors, exceptions, packages (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=oracle/plsql DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../../sql/seed/oracle.sql, then @oracle.sql.
--          In SQL*Plus or SQLcl type SET SERVEROUTPUT ON first if you want to see the
--          DBMS_OUTPUT lines as well.
--
-- PL/SQL is Oracle's procedural language. Code runs inside the database, next to the
-- data, so a loop over rows costs no network round trips. Every block below writes what
-- it computed into the table lesson_log, because the checks can only compare query
-- results: DBMS_OUTPUT text goes to a buffer that only the client prints (section 9).

CREATE TABLE lesson_log (
    seq   NUMBER GENERATED ALWAYS AS IDENTITY,
    topic VARCHAR2(30)       NOT NULL,
    msg   VARCHAR2(200 CHAR) NOT NULL        -- CHAR: 200 characters, not 200 bytes
);

-- A tiny procedure so the blocks below stay short. A stored procedure is just a named
-- block; CREATE OR REPLACE keeps grants on it when you change the code. It cuts the message
-- to the column's 200 characters: an exception handler that logs a long SQLERRM must not
-- fail itself, or the error it was called for is lost.
CREATE OR REPLACE PROCEDURE log_it(p_topic IN VARCHAR2, p_msg IN VARCHAR2) IS
BEGIN
    INSERT INTO lesson_log (topic, msg) VALUES (p_topic, SUBSTR(p_msg, 1, 200));
END log_it;
/

-- 1. An anonymous block: DECLARE (optional) ... BEGIN ... EXCEPTION (optional) ... END.
--    %TYPE declares a variable with the type of a column, so the code keeps working when
--    the column changes from NUMBER(10,2) to NUMBER(12,2). SELECT ... INTO must return
--    exactly one row (sections 6 and 7 show what happens otherwise).
DECLARE
    v_name   employees.first_name%TYPE;
    v_salary employees.salary%TYPE;
    c_raise  CONSTANT NUMBER := 0.10;       -- CONSTANT: assigning to it is a compile error
    v_new    NUMBER;
    v_unset  NUMBER;                        -- every variable starts as NULL
BEGIN
    SELECT first_name, salary INTO v_name, v_salary FROM employees WHERE emp_id = 9;
    v_new := v_salary * (1 + c_raise);      -- := assigns, = compares
    log_it('variables', v_name || ' ' || v_salary || ' -> ' || v_new);
    log_it('variables', 'unassigned is null: ' || CASE WHEN v_unset IS NULL THEN 'yes' ELSE 'no' END);
END;
/

-- check: variables
SELECT msg FROM lesson_log WHERE topic = 'variables' ORDER BY seq;

-- 2. %ROWTYPE: one record variable with a field per column of a table (or cursor).
--    Handy for SELECT * INTO and for passing a whole row around.
DECLARE
    r_dept departments%ROWTYPE;
BEGIN
    SELECT * INTO r_dept FROM departments WHERE dept_id = 6;
    log_it('rowtype', r_dept.dept_name || ' in ' || r_dept.location || ', parent ' || r_dept.parent_dept_id);
END;
/

-- check: rowtype
SELECT msg FROM lesson_log WHERE topic = 'rowtype' ORDER BY seq;

-- 3. IF / ELSIF / ELSE and the CASE statement. Note the spelling ELSIF (no E) and that a
--    CASE *statement* with no matching WHEN and no ELSE raises CASE_NOT_FOUND, while a
--    CASE *expression* would just return NULL.
DECLARE
    v_band VARCHAR2(10);
BEGIN
    FOR r IN (SELECT first_name, salary, job_title FROM employees WHERE emp_id IN (1, 7, 16) ORDER BY emp_id) LOOP
        IF r.salary >= 200000 THEN
            v_band := 'top';
        ELSIF r.salary >= 100000 THEN
            v_band := 'senior';
        ELSE
            v_band := 'standard';
        END IF;
        CASE
            WHEN r.job_title LIKE '%Engineer%' THEN log_it('if_case', r.first_name || ': ' || v_band || ', engineering');
            WHEN r.job_title = 'CEO'           THEN log_it('if_case', r.first_name || ': ' || v_band || ', board');
            ELSE                                    log_it('if_case', r.first_name || ': ' || v_band || ', other');
        END CASE;
    END LOOP;
END;
/

-- check: if_case
SELECT msg FROM lesson_log WHERE topic = 'if_case' ORDER BY seq;

-- 4. The three loops. A basic LOOP needs EXIT WHEN (or it never ends); WHILE tests before
--    each pass; a numeric FOR declares its own counter, which you cannot assign to.
--    REVERSE counts down but the range is still written low..high.
DECLARE
    i       PLS_INTEGER := 0;               -- PLS_INTEGER: fast machine integer for counters
    v_total PLS_INTEGER := 0;
    v_list  VARCHAR2(100);
BEGIN
    LOOP
        i := i + 1;
        v_total := v_total + i;
        EXIT WHEN i = 10;
    END LOOP;
    log_it('loops', 'basic loop sum 1..10 = ' || v_total);

    i := 1;
    WHILE i < 100 LOOP
        i := i * 3;
    END LOOP;
    log_it('loops', 'while: first power of 3 >= 100 = ' || i);

    FOR k IN REVERSE 1 .. 5 LOOP
        CONTINUE WHEN k = 3;                -- skip one pass (11g+)
        v_list := v_list || k;
    END LOOP;
    log_it('loops', 'for reverse without 3 = ' || v_list);
END;
/

-- check: loops
SELECT msg FROM lesson_log WHERE topic = 'loops' ORDER BY seq;

-- 5. Cursors. Every SELECT in PL/SQL is a cursor; declaring one by name lets you control
--    it. The explicit way is OPEN / FETCH / EXIT WHEN %NOTFOUND / CLOSE. The cursor FOR
--    loop does all four for you (and fetches 100 rows at a time behind the scenes), so it
--    is the one to use unless you need the manual control. Cursors can take parameters.
DECLARE
    CURSOR c_dept (p_dept employees.dept_id%TYPE) IS
        SELECT first_name, salary FROM employees WHERE dept_id = p_dept ORDER BY salary DESC, emp_id;
    r c_dept%ROWTYPE;                        -- %ROWTYPE of a cursor: one field per select column
    v_names VARCHAR2(200);
BEGIN
    OPEN c_dept(7);
    LOOP
        FETCH c_dept INTO r;
        EXIT WHEN c_dept%NOTFOUND;           -- test right after FETCH, before using r
        v_names := v_names || r.first_name || ' ';
    END LOOP;
    log_it('cursors', 'explicit: ' || RTRIM(v_names) || ' (' || c_dept%ROWCOUNT || ' rows)');
    CLOSE c_dept;                            -- forgetting CLOSE leaks open cursors (ORA-01000)

    v_names := NULL;
    FOR r2 IN c_dept(6) LOOP
        v_names := v_names || r2.first_name || ' ';
    END LOOP;
    log_it('cursors', 'cursor for loop: ' || RTRIM(v_names));

    -- implicit cursor attributes: SQL%ROWCOUNT after any DML
    UPDATE employees SET salary = salary WHERE dept_id = 5;
    log_it('cursors', 'update touched ' || SQL%ROWCOUNT || ' rows');
END;
/

-- check: cursors
SELECT msg FROM lesson_log WHERE topic = 'cursors' ORDER BY seq;

-- 6. Predefined exceptions. SELECT INTO with no row raises NO_DATA_FOUND, with two or more
--    TOO_MANY_ROWS. A nested BEGIN ... EXCEPTION ... END handles the error locally and
--    lets the outer block carry on. SQLCODE and SQLERRM describe the error being handled.
BEGIN
    DECLARE
        v_name employees.first_name%TYPE;
    BEGIN
        SELECT first_name INTO v_name FROM employees WHERE emp_id = 999;
    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            log_it('exceptions', 'no_data_found, sqlcode ' || SQLCODE);
    END;

    DECLARE
        v_name employees.first_name%TYPE;
    BEGIN
        SELECT first_name INTO v_name FROM employees WHERE dept_id = 6;
    EXCEPTION
        WHEN TOO_MANY_ROWS THEN
            log_it('exceptions', 'too_many_rows, sqlcode ' || SQLCODE);
    END;

    DECLARE
        v_ratio NUMBER;
    BEGIN
        v_ratio := 1 / 0;
    EXCEPTION
        WHEN OTHERS THEN                    -- catch-all: log it, then usually RAISE again
            log_it('exceptions', 'others: ' || SQLERRM);
    END;
END;
/

-- check: predefined_exceptions
SELECT msg FROM lesson_log WHERE topic = 'exceptions' ORDER BY seq;

-- An error message can be much longer than the log column (and é takes two bytes).
BEGIN
    RAISE_APPLICATION_ERROR(-20003, RPAD('é', 300, 'é'));
EXCEPTION
    WHEN OTHERS THEN
        log_it('long_error', SQLERRM);
END;
/

-- check: long_error_is_cut
SELECT LENGTH(msg) AS stored_characters FROM lesson_log WHERE topic = 'long_error';

-- 7. Your own errors. A user-defined EXCEPTION is raised with RAISE and has SQLCODE 1
--    ("User-Defined Exception"). RAISE_APPLICATION_ERROR(-20000 .. -20999, text) raises
--    an error with your own number and message, which is what the calling application
--    sees. PRAGMA EXCEPTION_INIT gives a name to any ORA- number so you can catch it.
DECLARE
    e_salary_too_low EXCEPTION;
    e_fk_violation   EXCEPTION;
    PRAGMA EXCEPTION_INIT(e_fk_violation, -2291);  -- ORA-02291: parent key not found
    v_salary employees.salary%TYPE;
BEGIN
    BEGIN
        SELECT salary INTO v_salary FROM employees WHERE emp_id = 20;
        IF v_salary < 70000 THEN
            RAISE e_salary_too_low;
        END IF;
    EXCEPTION
        WHEN e_salary_too_low THEN
            log_it('user_errors', 'user-defined, sqlcode ' || SQLCODE);
    END;

    BEGIN
        RAISE_APPLICATION_ERROR(-20001, 'Salary ' || v_salary || ' is below the floor');
    EXCEPTION
        WHEN OTHERS THEN
            log_it('user_errors', SQLCODE || ': ' || SQLERRM);
    END;

    BEGIN
        UPDATE employees SET dept_id = 99 WHERE emp_id = 20;
    EXCEPTION
        WHEN e_fk_violation THEN
            log_it('user_errors', 'named ORA-02291 caught');
    END;
END;
/

-- check: user_errors
SELECT msg FROM lesson_log WHERE topic = 'user_errors' ORDER BY seq;

-- An exception nobody handles ends the block with an error, and Oracle rolls back the
-- work of that block (statement-level atomicity: the whole anonymous block is one call).
-- expect-error
BEGIN
    log_it('unhandled', 'this row is rolled back with the failed block');
    RAISE_APPLICATION_ERROR(-20002, 'Nobody catches this');
END;
/

-- check: unhandled_rolled_back
SELECT COUNT(*) AS rows_left FROM lesson_log WHERE topic = 'unhandled';

-- 8. Packages: a specification (the public interface) and a body (the code). Callers
--    depend only on the spec, so you can change the body without invalidating them.
--    Package variables keep their value for the whole session (session state), and
--    private helpers live only in the body.
CREATE OR REPLACE PACKAGE payroll AS
    c_floor CONSTANT NUMBER := 65000;
    FUNCTION annual_bonus(p_emp_id IN employees.emp_id%TYPE) RETURN NUMBER;
    PROCEDURE give_raise(p_emp_id IN employees.emp_id%TYPE, p_pct IN NUMBER);
    FUNCTION raises_given RETURN PLS_INTEGER;
END payroll;
/

CREATE OR REPLACE PACKAGE BODY payroll AS
    g_raises PLS_INTEGER := 0;             -- private session state

    FUNCTION bonus_rate(p_job IN VARCHAR2) RETURN NUMBER IS   -- private: not in the spec
    BEGIN
        RETURN CASE WHEN p_job LIKE '%Manager%' THEN 0.15 ELSE 0.05 END;
    END bonus_rate;

    FUNCTION annual_bonus(p_emp_id IN employees.emp_id%TYPE) RETURN NUMBER IS
        r employees%ROWTYPE;
    BEGIN
        SELECT * INTO r FROM employees WHERE emp_id = p_emp_id;
        RETURN ROUND(r.salary * bonus_rate(r.job_title), 2);
    END annual_bonus;

    PROCEDURE give_raise(p_emp_id IN employees.emp_id%TYPE, p_pct IN NUMBER) IS
    BEGIN
        IF p_pct > 20 THEN
            RAISE_APPLICATION_ERROR(-20010, 'Raises above 20% need approval');
        END IF;
        UPDATE employees SET salary = GREATEST(c_floor, ROUND(salary * (1 + p_pct / 100), 2))
        WHERE emp_id = p_emp_id;
        IF SQL%ROWCOUNT = 0 THEN
            RAISE NO_DATA_FOUND;
        END IF;
        g_raises := g_raises + 1;
    END give_raise;

    FUNCTION raises_given RETURN PLS_INTEGER IS
    BEGIN
        RETURN g_raises;
    END raises_given;
END payroll;
/

BEGIN
    payroll.give_raise(16, 10);   -- 70000 -> 77000
    payroll.give_raise(20, 5);    -- 60000 * 1.05 = 63000, lifted to the 65000 floor
    log_it('package', 'raises given this session: ' || payroll.raises_given);
END;
/

COMMIT;

-- A package function without side effects can be called from plain SQL.
-- check: package_from_sql
SELECT emp_id, first_name, salary, payroll.annual_bonus(emp_id) AS bonus
FROM employees
WHERE emp_id IN (5, 16, 20)
ORDER BY emp_id;

-- The package variable survived between the two blocks: same session, same state.
BEGIN
    payroll.give_raise(18, 2);
    log_it('package', 'and after one more call: ' || payroll.raises_given);
END;
/

-- check: package_state
SELECT msg FROM lesson_log WHERE topic = 'package' ORDER BY seq;

-- 9. DBMS_OUTPUT.PUT_LINE writes to a buffer inside the session; it is the client
--    (SQL*Plus SET SERVEROUTPUT ON, SQL Developer, the driver) that reads the buffer
--    after the call and prints it. Nothing is printed while the block runs, and a job
--    with no client loses it. Reading the buffer back ourselves shows the mechanism.
DECLARE
    v_line   VARCHAR2(200);
    v_status INTEGER;
BEGIN
    DBMS_OUTPUT.ENABLE(NULL);              -- NULL = unlimited buffer
    DBMS_OUTPUT.PUT_LINE('hello from PL/SQL');
    DBMS_OUTPUT.PUT_LINE('second line');
    LOOP
        DBMS_OUTPUT.GET_LINE(v_line, v_status);   -- status 1 = buffer empty
        EXIT WHEN v_status = 1;
        log_it('dbms_output', 'buffered: ' || v_line);
    END LOOP;
END;
/

-- check: dbms_output_buffer
SELECT msg FROM lesson_log WHERE topic = 'dbms_output' ORDER BY seq;

COMMIT;
