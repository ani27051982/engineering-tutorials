-- Common table expressions: WITH, several CTEs, recursive CTEs (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/ctes DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- Oracle writes a recursive CTE with plain WITH (no RECURSIVE keyword) and REQUIRES a
-- column list after its name: WITH org (emp_id, first_name, ...) AS (...). Oracle's older
-- CONNECT BY syntax does the same walks; one example is at the end.
--
-- WITH name AS (SELECT ...) gives a subquery a name for the rest of ONE statement. It reads
-- top to bottom like a series of steps, can be referenced more than once, and, with
-- RECURSIVE, can refer to itself to walk hierarchies (the org chart in employees.manager_id,
-- the department tree in departments.parent_dept_id) or generate rows (a calendar).

-- 1. A basic CTE: name a step, then query it like a table.
-- check: basic_cte
WITH dept_avg AS (
    SELECT dept_id, ROUND(AVG(salary), 2) AS avg_salary, COUNT(*) AS headcount
    FROM employees
    WHERE dept_id IS NOT NULL
    GROUP BY dept_id
)
SELECT d.dept_name, a.headcount, a.avg_salary
FROM dept_avg a
JOIN departments d ON d.dept_id = a.dept_id
WHERE a.headcount >= 3
ORDER BY a.avg_salary DESC;

-- 2. Several CTEs, separated by commas; each may use the ones before it.
--    Revenue per customer -> the average of those -> customers above that average.
-- check: multiple_ctes
WITH customer_revenue AS (
    SELECT o.customer_id, SUM(oi.quantity * oi.unit_price) AS revenue
    FROM orders o
    JOIN order_items oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
    GROUP BY o.customer_id
),
average_revenue AS (
    SELECT AVG(revenue) AS avg_revenue FROM customer_revenue
)
SELECT c.customer_name, r.revenue
FROM customer_revenue r
JOIN customers c ON c.customer_id = r.customer_id
CROSS JOIN average_revenue a
WHERE r.revenue > a.avg_revenue
ORDER BY r.revenue DESC;

-- 3. One CTE read three times: the largest and the smallest departments (a subquery would be
--    written out three times).
-- check: cte_referenced_twice
WITH headcounts AS (
    SELECT dept_id, COUNT(*) AS headcount FROM employees WHERE dept_id IS NOT NULL GROUP BY dept_id
)
SELECT dept_id, headcount
FROM headcounts
WHERE headcount = (SELECT MAX(headcount) FROM headcounts)
   OR headcount = (SELECT MIN(headcount) FROM headcounts)
ORDER BY headcount DESC, dept_id;

-- 4. A recursive CTE has two parts joined by UNION ALL: the ANCHOR (where to start) and the
--    RECURSIVE member (how to get the next level from the previous one). It repeats until
--    the recursive member returns no rows. The org chart from the CEO down, with each
--    person's level and their chain of managers.
--    The anchor fixes each column's type, so path and sort_key are CAST to a size that
--    fits the longest chain. sort_key (zero-padded ids) orders the result as an indented tree.
-- check: org_chart
WITH org (emp_id, first_name, lvl, path, sort_key) AS (
    SELECT emp_id, first_name, 1,
           CAST(first_name AS VARCHAR2(500)),
           CAST(LPAD(emp_id, 3, '0') AS VARCHAR2(200))
    FROM employees
    WHERE manager_id IS NULL
    UNION ALL
    SELECT e.emp_id, e.first_name, o.lvl + 1,
           o.path || ' > ' || e.first_name,
           o.sort_key || '/' || LPAD(e.emp_id, 3, '0')
    FROM employees e
    JOIN org o ON e.manager_id = o.emp_id
)
SELECT emp_id, first_name, lvl, path
FROM org
ORDER BY sort_key;

-- 5. Walking UP instead of down: Fatima's chain of managers to the top.
-- check: management_chain
WITH chain (emp_id, first_name, manager_id, steps_up) AS (
    SELECT emp_id, first_name, manager_id, 0
    FROM employees
    WHERE emp_id = 19
    UNION ALL
    SELECT m.emp_id, m.first_name, m.manager_id, c.steps_up + 1
    FROM employees m
    JOIN chain c ON m.emp_id = c.manager_id
)
SELECT steps_up, emp_id, first_name
FROM chain
ORDER BY steps_up;

-- 6. The department tree, with depth. Two roots: Head Office and Legal.
-- check: department_tree
WITH tree (dept_id, dept_name, depth, sort_key) AS (
    SELECT dept_id, dept_name, 0, CAST(LPAD(dept_id, 2, '0') AS VARCHAR2(100))
    FROM departments
    WHERE parent_dept_id IS NULL
    UNION ALL
    SELECT d.dept_id, d.dept_name, t.depth + 1, t.sort_key || '/' || LPAD(d.dept_id, 2, '0')
    FROM departments d
    JOIN tree t ON d.parent_dept_id = t.dept_id
)
SELECT dept_id, dept_name, depth
FROM tree
ORDER BY sort_key;

-- Headcount of every department INCLUDING its sub-departments: first pair every department
-- with itself and all its descendants, then count the employees of the descendants.
-- Engineering (2) = Vikram + Platform (5) + Data (4) = 10.
-- check: subtree_headcount
WITH subtree (root_id, dept_id) AS (
    SELECT dept_id, dept_id
    FROM departments
    UNION ALL
    SELECT s.root_id, d.dept_id
    FROM departments d
    JOIN subtree s ON d.parent_dept_id = s.dept_id
)
SELECT r.dept_id, r.dept_name, COUNT(e.emp_id) AS headcount_incl_children
FROM subtree s
JOIN departments r     ON r.dept_id = s.root_id
LEFT JOIN employees e  ON e.dept_id = s.dept_id
GROUP BY r.dept_id, r.dept_name
ORDER BY r.dept_id;

-- 7. Generating rows: a calendar of 1 to 14 January 2025. Left-joined to North's sales it
--    turns the three missing days (4, 5 and 9 January) into rows with 0 instead of leaving them out.
--    (The classic Oracle idiom is SELECT DATE '2025-01-01' + LEVEL - 1 FROM dual CONNECT BY LEVEL <= 14.)
-- check: fill_missing_days
WITH calendar (cal_day) AS (
    SELECT DATE '2025-01-01' FROM dual
    UNION ALL
    SELECT cal_day + 1 FROM calendar WHERE cal_day < DATE '2025-01-14'
)
SELECT c.cal_day,
       COALESCE(s.amount, 0) AS amount,
       CASE WHEN s.amount IS NULL THEN 'missing' ELSE 'reported' END AS status
FROM calendar c
LEFT JOIN daily_sales s ON s.sale_date = c.cal_day AND s.region = 'North'
ORDER BY c.cal_day;

-- 8. Recursion depth. Oracle has no depth limit: a recursive member without a stopping
--    condition runs until it fails or is cancelled (it does stop with ORA-32044 when it
--    detects a cycle). MySQL stops at cte_max_recursion_depth (1000), SQL Server at MAXRECURSION (100).
-- check: count_to_200
WITH numbers (n) AS (
    SELECT 1 FROM dual
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 200
)
SELECT COUNT(*) AS how_many, SUM(n) AS total FROM numbers;

-- 9. Cycles. Bad data can make a hierarchy loop (1 reports to 2, 2 to 3, 3 to 1). The
--    CYCLE clause (Oracle 11gR2+, PostgreSQL 14+) marks the row that closes a loop with
--    the TO value and stops recursing from it. MySQL and SQL Server do the same by hand
--    with a path string.
CREATE TABLE reports_to (emp NUMBER(10) PRIMARY KEY, boss NUMBER(10) NOT NULL);
INSERT INTO reports_to (emp, boss) VALUES (1, 2), (2, 3), (3, 1);

-- check: cycle_detection
WITH walk (node, depth) AS (
    SELECT 1, 0 FROM dual
    UNION ALL
    SELECT r.boss, w.depth + 1
    FROM walk w
    JOIN reports_to r ON r.emp = w.node
) CYCLE node SET closes_loop TO 'Y' DEFAULT 'N'
SELECT node, depth, closes_loop
FROM walk
ORDER BY depth;

-- 10. CONNECT BY: Oracle's own hierarchical query, older than recursive WITH and still
--     common. LEVEL is the depth, SYS_CONNECT_BY_PATH builds the path, ORDER SIBLINGS BY
--     sorts within each level, and NOCYCLE / CONNECT_BY_ISCYCLE handle loops.
-- show: connect_by_org_chart
SELECT emp_id, first_name, LEVEL AS lvl, LTRIM(SYS_CONNECT_BY_PATH(first_name, ' > '), ' > ') AS path
FROM employees
START WITH manager_id IS NULL
CONNECT BY PRIOR emp_id = manager_id
ORDER SIBLINGS BY emp_id;
