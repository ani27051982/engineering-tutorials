-- Bulk processing in PL/SQL: BULK COLLECT, LIMIT, FORALL, SAVE EXCEPTIONS (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=oracle/bulkcollect DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../../sql/seed/oracle.sql, then @oracle.sql.
--
-- Why bulk? PL/SQL code runs in the PL/SQL engine, SQL statements run in the SQL engine.
-- Each time a loop sends one SQL statement for one row, control switches engines and
-- back (a "context switch"). With 100 000 rows that is 100 000 switches. BULK COLLECT
-- fetches many rows in one switch into a collection, FORALL sends one DML statement
-- with a whole collection of bind values in one switch. Same work, a fraction of the
-- overhead. (Section 1 times both; the timings are shown, not checked.)

CREATE TABLE lesson_log (
    seq   NUMBER GENERATED ALWAYS AS IDENTITY,
    topic VARCHAR2(30)  NOT NULL,
    msg   VARCHAR2(200) NOT NULL
);

-- The log is written in an autonomous transaction, so a ROLLBACK in a block does not
-- take the log rows with it (section 4 rolls back its demo changes).
CREATE OR REPLACE PROCEDURE log_autonomous(p_topic VARCHAR2, p_msg VARCHAR2) IS
    PRAGMA AUTONOMOUS_TRANSACTION;          -- commits on its own, independent of the caller
BEGIN
    INSERT INTO lesson_log (topic, msg) VALUES (p_topic, p_msg);
    COMMIT;
END log_autonomous;
/

CREATE TABLE readings (
    reading_id NUMBER PRIMARY KEY,
    sensor     VARCHAR2(10) NOT NULL,
    value      NUMBER NOT NULL
);

CREATE TABLE readings_copy_slow (reading_id NUMBER PRIMARY KEY, value NUMBER);
CREATE TABLE readings_copy_fast (reading_id NUMBER PRIMARY KEY, value NUMBER);

-- 20 000 rows to play with. CONNECT BY LEVEL is a quick row generator.
INSERT INTO readings
SELECT LEVEL, 'S' || MOD(LEVEL, 4), MOD(LEVEL * 7, 100)
FROM dual CONNECT BY LEVEL <= 20000;
COMMIT;

CREATE TABLE timings (approach VARCHAR2(30), hundredths NUMBER);

-- 1. Row by row versus bulk. The slow version is the classic "cursor loop with an
--    INSERT inside": one context switch per row for the INSERT. The fast version fetches
--    everything into two collections and inserts them with one FORALL.
--    DBMS_UTILITY.GET_TIME returns hundredths of a second.
DECLARE
    t0 PLS_INTEGER;
BEGIN
    t0 := DBMS_UTILITY.GET_TIME;
    FOR r IN (SELECT reading_id, value FROM readings) LOOP
        INSERT INTO readings_copy_slow VALUES (r.reading_id, r.value);
    END LOOP;
    INSERT INTO timings VALUES ('row by row', DBMS_UTILITY.GET_TIME - t0);
END;
/

DECLARE
    TYPE t_ids    IS TABLE OF readings.reading_id%TYPE;
    TYPE t_values IS TABLE OF readings.value%TYPE;
    l_ids    t_ids;
    l_values t_values;
    t0 PLS_INTEGER;
BEGIN
    t0 := DBMS_UTILITY.GET_TIME;
    SELECT reading_id, value BULK COLLECT INTO l_ids, l_values FROM readings;
    FORALL i IN 1 .. l_ids.COUNT
        INSERT INTO readings_copy_fast VALUES (l_ids(i), l_values(i));
    INSERT INTO timings VALUES ('bulk collect + forall', DBMS_UTILITY.GET_TIME - t0);
END;
/
COMMIT;

-- Usually 5 to 20 times faster; the exact numbers depend on the machine.
-- (Fastest of all is no PL/SQL: INSERT INTO ... SELECT. Use PL/SQL only when each row
-- needs logic that SQL cannot express.)
-- show: timings
SELECT approach, hundredths FROM timings ORDER BY approach;

-- check: both_copies_complete
SELECT (SELECT COUNT(*) FROM readings_copy_slow) AS slow_rows,
       (SELECT COUNT(*) FROM readings_copy_fast) AS fast_rows
FROM dual;

-- 2. BULK COLLECT ... LIMIT. Collecting a whole big table at once puts it all in session
--    memory (PGA). With an explicit cursor and LIMIT you process it in batches of a
--    fixed size. The classic bug: EXIT WHEN c%NOTFOUND straight after the FETCH. The
--    last batch is usually partial, %NOTFOUND is already TRUE for it, and those rows are
--    silently skipped. 20 000 rows in batches of 3 000: the wrong loop loses 2 000.
DECLARE
    CURSOR c IS SELECT reading_id FROM readings ORDER BY reading_id;
    TYPE t_ids IS TABLE OF readings.reading_id%TYPE;
    l_ids     t_ids;
    v_rows    PLS_INTEGER := 0;
    v_batches PLS_INTEGER := 0;
BEGIN
    -- wrong
    OPEN c;
    LOOP
        FETCH c BULK COLLECT INTO l_ids LIMIT 3000;
        EXIT WHEN c%NOTFOUND;
        v_rows := v_rows + l_ids.COUNT;
        v_batches := v_batches + 1;
    END LOOP;
    CLOSE c;
    log_autonomous('limit', 'exit on %NOTFOUND first: ' || v_rows || ' rows in ' || v_batches || ' batches');

    -- right: process the batch, then exit (or exit when the batch is empty)
    v_rows := 0; v_batches := 0;
    OPEN c;
    LOOP
        FETCH c BULK COLLECT INTO l_ids LIMIT 3000;
        EXIT WHEN l_ids.COUNT = 0;
        v_rows := v_rows + l_ids.COUNT;
        v_batches := v_batches + 1;
    END LOOP;
    CLOSE c;
    log_autonomous('limit', 'exit on empty batch: ' || v_rows || ' rows in ' || v_batches || ' batches');
END;
/

-- check: limit_last_batch
SELECT msg FROM lesson_log WHERE topic = 'limit' ORDER BY seq;

-- 3. BULK COLLECT never raises NO_DATA_FOUND: with no rows you get an empty collection.
--    Test .COUNT, not the exception. Collections of records work too.
DECLARE
    TYPE t_emp IS TABLE OF employees%ROWTYPE;
    l_emps t_emp;
BEGIN
    SELECT * BULK COLLECT INTO l_emps FROM employees WHERE dept_id = 99;
    log_autonomous('records', 'dept 99: ' || l_emps.COUNT || ' rows, no exception');

    SELECT * BULK COLLECT INTO l_emps FROM employees WHERE dept_id = 7 ORDER BY emp_id;
    FOR i IN 1 .. l_emps.COUNT LOOP
        log_autonomous('records', l_emps(i).first_name || ' ' || l_emps(i).job_title);
    END LOOP;
END;
/

-- check: collect_records
SELECT msg FROM lesson_log WHERE topic = 'records' ORDER BY seq;

-- 4. FORALL with SQL%BULK_ROWCOUNT and RETURNING ... BULK COLLECT INTO.
--    FORALL is not a loop: it is one statement executed with many sets of binds, and the
--    body must be exactly one DML statement. SQL%BULK_ROWCOUNT(i) tells how many rows
--    the i-th set touched; RETURNING BULK COLLECT gets the new values back without
--    another query.
DECLARE
    TYPE t_sensors IS TABLE OF VARCHAR2(10);
    TYPE t_nums    IS TABLE OF NUMBER;
    l_sensors t_sensors := t_sensors('S1', 'S3', 'S9');
    l_ids     t_nums;
BEGIN
    FORALL i IN 1 .. l_sensors.COUNT
        UPDATE readings SET value = value + 1000 WHERE sensor = l_sensors(i) AND reading_id <= 8;
    FOR i IN 1 .. l_sensors.COUNT LOOP
        log_autonomous('forall', l_sensors(i) || ' updated ' || SQL%BULK_ROWCOUNT(i));
    END LOOP;

    FORALL i IN 1 .. l_sensors.COUNT
        DELETE FROM readings WHERE sensor = l_sensors(i) AND reading_id <= 8
        RETURNING reading_id BULK COLLECT INTO l_ids;
    log_autonomous('forall', 'deleted ' || l_ids.COUNT || ' rows, ids returned in one collection');
    ROLLBACK;                              -- undo the demo; the log is autonomous
END;
/

-- check: forall_rowcounts
SELECT msg FROM lesson_log WHERE topic = 'forall' ORDER BY seq;

-- 5. FORALL ... SAVE EXCEPTIONS. Without it, the first failing row stops the FORALL (rows
--    already done stay done, inside the transaction, if the exception is handled). With it, every row is tried, and
--    at the end Oracle raises ORA-24381 once. SQL%BULK_EXCEPTIONS lists each failure:
--    ERROR_INDEX is the position in the collection, ERROR_CODE the positive ORA- number.
CREATE TABLE sensor_limits (
    sensor    VARCHAR2(10) PRIMARY KEY,
    max_value NUMBER NOT NULL CHECK (max_value BETWEEN 0 AND 500)
);

DECLARE
    TYPE t_limits IS TABLE OF sensor_limits%ROWTYPE;
    l_limits t_limits := t_limits();
    e_bulk_errors EXCEPTION;
    PRAGMA EXCEPTION_INIT(e_bulk_errors, -24381);
BEGIN
    l_limits.EXTEND(5);
    l_limits(1).sensor := 'S0'; l_limits(1).max_value := 100;
    l_limits(2).sensor := 'S1'; l_limits(2).max_value := 900;    -- check constraint
    l_limits(3).sensor := 'S2'; l_limits(3).max_value := 200;
    l_limits(4).sensor := 'S0'; l_limits(4).max_value := 150;    -- duplicate key
    l_limits(5).sensor := 'S3'; l_limits(5).max_value := 300;

    FORALL i IN 1 .. l_limits.COUNT SAVE EXCEPTIONS
        INSERT INTO sensor_limits VALUES l_limits(i);           -- a whole record as the row
EXCEPTION
    WHEN e_bulk_errors THEN
        log_autonomous('save_exceptions', SQL%BULK_EXCEPTIONS.COUNT || ' rows failed');
        FOR j IN 1 .. SQL%BULK_EXCEPTIONS.COUNT LOOP
            log_autonomous('save_exceptions',
                'row ' || SQL%BULK_EXCEPTIONS(j).ERROR_INDEX
                || ' (' || l_limits(SQL%BULK_EXCEPTIONS(j).ERROR_INDEX).sensor || ')'
                || ' ORA-' || LPAD(SQL%BULK_EXCEPTIONS(j).ERROR_CODE, 5, '0'));
        END LOOP;
END;
/
COMMIT;

-- check: save_exceptions
SELECT msg FROM lesson_log WHERE topic = 'save_exceptions' ORDER BY seq;

-- The good rows went in.
-- check: good_rows_kept
SELECT sensor, max_value FROM sensor_limits ORDER BY sensor;

-- 6. FORALL needs a dense range for 1 .. COUNT. After deleting elements from a nested
--    table, use INDICES OF (skip the holes) or VALUES OF (an index collection).
DECLARE
    TYPE t_nums IS TABLE OF NUMBER;
    l_ids t_nums := t_nums(101, 102, 103, 104, 105);
BEGIN
    l_ids.DELETE(2);
    l_ids.DELETE(4);
    FORALL i IN INDICES OF l_ids
        INSERT INTO readings_copy_fast VALUES (l_ids(i) + 100000, 0);
    log_autonomous('indices_of', 'inserted ' || SQL%ROWCOUNT || ' of ' || l_ids.COUNT || ' remaining elements');
END;
/
COMMIT;

-- check: indices_of
SELECT msg FROM lesson_log WHERE topic = 'indices_of' ORDER BY seq;

-- check: sparse_rows
SELECT reading_id FROM readings_copy_fast WHERE reading_id > 100000 ORDER BY reading_id;
