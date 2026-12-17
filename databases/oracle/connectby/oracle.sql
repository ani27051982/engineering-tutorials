-- Hierarchical queries: CONNECT BY and recursive WITH (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=oracle/connectby DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../../sql/seed/oracle.sql, then @oracle.sql.
--
-- A tree stored as "each row points at its parent" (employees.manager_id,
-- departments.parent_dept_id) needs a query that follows the pointers any number of
-- levels deep. Oracle has had its own syntax for this since version 2: START WITH picks
-- the roots, CONNECT BY PRIOR says how a parent row links to its children. The standard
-- recursive WITH (Oracle 11gR2+) does the same and works on every database; section 8
-- puts the two side by side.
--
-- The org chart in the seed: Asha (CEO) -> Vikram, Claire, Rahul, Hugo;
-- Vikram -> Meera, Tom; Meera -> Priya, Arjun, Sara; Priya -> Fatima; and so on.

-- 1. Top-down from the root. PRIOR marks the column of the parent row: "the child's
--    manager_id equals the PRIOR (parent's) emp_id". LEVEL is 1 for the roots.
--    Without ORDER SIBLINGS BY the order of brothers and sisters is not guaranteed.
-- check: org_chart
SELECT LEVEL AS lvl,
       LPAD(' ', 2 * (LEVEL - 1)) || first_name AS name,
       job_title
FROM employees
START WITH manager_id IS NULL
CONNECT BY PRIOR emp_id = manager_id
ORDER SIBLINGS BY first_name;

-- 2. SYS_CONNECT_BY_PATH builds the path from the root as a string; CONNECT_BY_ROOT
--    returns a column of the root row; CONNECT_BY_ISLEAF is 1 for rows with no children.
--    Here we START WITH Vikram (the CTO) to get the engineering branch only.
-- check: path_root_leaf
SELECT first_name,
       SYS_CONNECT_BY_PATH(first_name, '/') AS path,
       CONNECT_BY_ROOT first_name              AS branch_head,
       CONNECT_BY_ISLEAF                       AS is_leaf
FROM employees
START WITH emp_id = 2
CONNECT BY PRIOR emp_id = manager_id
ORDER SIBLINGS BY first_name;

-- 3. Several roots at once: every direct report of the CEO starts its own tree, and
--    CONNECT_BY_ROOT tells you which tree a row is in. Then it is a normal GROUP BY:
--    head count and payroll of each executive's organisation (the executive included).
-- check: org_size_per_executive
SELECT CONNECT_BY_ROOT first_name AS executive,
       COUNT(*)                   AS people,
       SUM(salary)                AS payroll,
       MAX(LEVEL)                 AS depth
FROM employees
START WITH manager_id = 1
CONNECT BY PRIOR emp_id = manager_id
GROUP BY CONNECT_BY_ROOT first_name
ORDER BY people DESC, executive;

-- 4. Bottom-up: put PRIOR on the other side and the query climbs from a leaf to the
--    root. Fatima's chain of command:
-- check: chain_of_command
SELECT LEVEL AS steps_up, first_name, job_title
FROM employees
START WITH emp_id = 19
CONNECT BY emp_id = PRIOR manager_id
ORDER BY LEVEL;

-- 5. WHERE versus a condition in CONNECT BY. WHERE runs after the tree is built and
--    removes single rows (their children stay). A condition in CONNECT BY stops the walk,
--    so a whole branch disappears. Both below drop "Meera"; only the second drops her team.
-- check: where_filters_rows
SELECT first_name, LEVEL AS lvl
FROM employees
WHERE first_name <> 'Meera'
START WITH emp_id = 2
CONNECT BY PRIOR emp_id = manager_id
ORDER SIBLINGS BY first_name;

-- check: connect_by_prunes_branch
SELECT first_name, LEVEL AS lvl
FROM employees
START WITH emp_id = 2
CONNECT BY PRIOR emp_id = manager_id AND first_name <> 'Meera'
ORDER SIBLINGS BY first_name;

-- 6. The department tree works the same way. Legal (dept 8) is a second root.
-- check: department_tree
SELECT LPAD(' ', 2 * (LEVEL - 1)) || dept_name AS department,
       SYS_CONNECT_BY_PATH(dept_id, '.')      AS outline
FROM departments
START WITH parent_dept_id IS NULL
CONNECT BY PRIOR dept_id = parent_dept_id
ORDER SIBLINGS BY dept_id;

-- 7. Cycles. Data entry errors make loops (A manages B manages A). CONNECT BY detects
--    them and stops with ORA-01436; NOCYCLE returns the rows anyway and
--    CONNECT_BY_ISCYCLE marks the row whose child would close the loop.
CREATE TABLE emp_loop AS SELECT emp_id, manager_id, first_name FROM employees;
UPDATE emp_loop SET manager_id = 19 WHERE emp_id = 1;   -- the CEO now reports to Fatima
COMMIT;

-- expect-error
SELECT first_name FROM emp_loop
START WITH emp_id = 1
CONNECT BY PRIOR emp_id = manager_id;

-- check: nocycle
SELECT first_name, LEVEL AS lvl, CONNECT_BY_ISCYCLE AS closes_loop
FROM emp_loop
WHERE CONNECT_BY_ISCYCLE = 1 OR LEVEL <= 2
START WITH emp_id = 1
CONNECT BY NOCYCLE PRIOR emp_id = manager_id
ORDER SIBLINGS BY first_name;

-- 8. The same org chart with the standard recursive WITH. The anchor member is the
--    START WITH, the recursive member is the CONNECT BY. Oracle wants the column list
--    after the CTE name. SEARCH DEPTH FIRST BY gives the ORDER SIBLINGS BY order, and
--    the CYCLE clause is the NOCYCLE + CONNECT_BY_ISCYCLE pair.
-- check: recursive_with
WITH org (emp_id, first_name, lvl, path) AS (
    SELECT emp_id, first_name, 1, CAST('/' || first_name AS VARCHAR2(400))
    FROM employees
    WHERE emp_id = 2
    UNION ALL
    SELECT e.emp_id, e.first_name, o.lvl + 1, o.path || '/' || e.first_name
    FROM employees e
    JOIN org o ON e.manager_id = o.emp_id
)
SEARCH DEPTH FIRST BY first_name SET sort_key
SELECT first_name, lvl, path
FROM org
ORDER BY sort_key;

-- The CYCLE clause on the looped table: the row that would repeat an emp_id is returned
-- once more, flagged, and not followed further.
-- check: recursive_with_cycle
WITH org (emp_id, first_name, lvl) AS (
    SELECT emp_id, first_name, 1 FROM emp_loop WHERE emp_id = 1
    UNION ALL
    SELECT e.emp_id, e.first_name, o.lvl + 1
    FROM emp_loop e JOIN org o ON e.manager_id = o.emp_id
)
SEARCH DEPTH FIRST BY first_name SET sort_key
CYCLE emp_id SET is_cycle TO 'Y' DEFAULT 'N'
SELECT first_name, lvl, is_cycle
FROM org
WHERE is_cycle = 'Y' OR lvl <= 2
ORDER BY sort_key;

-- 9. A well-known trick: CONNECT BY without PRIOR and a LEVEL limit generates rows.
--    Here, the first day of every month in 2024 (a calendar to outer join sales to).
--    The portable alternative is a recursive WITH; 23ai has no generate_series.
-- LEVEL cannot be used inside a subquery of the same block (ORA-01788), so generate
-- the months in a CTE and outer join to them: months without orders still show up.
-- check: row_generator
WITH months AS (
    SELECT LEVEL AS month_no, ADD_MONTHS(DATE '2024-01-01', LEVEL - 1) AS month_start
    FROM dual
    CONNECT BY LEVEL <= 12
)
SELECT m.month_no, m.month_start, COUNT(o.order_id) AS orders_placed
FROM months m
LEFT JOIN orders o
       ON o.order_date >= m.month_start AND o.order_date < ADD_MONTHS(m.month_start, 1)
GROUP BY m.month_no, m.month_start
ORDER BY m.month_no;
