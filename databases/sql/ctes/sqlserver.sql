-- Common table expressions: WITH, several CTEs, recursive CTEs (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/ctes DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--          Each statement marked expect-error sits in its own GO batch, because some
--          errors (conversions, compile errors) abort the rest of a batch.
--
-- SQL Server writes a recursive CTE with plain WITH (no RECURSIVE keyword). WITH must start
-- a statement, so the statement before it has to end with ';' (hence the habit ';WITH').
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
--    SQL Server requires the types of both parts to match EXACTLY (error 240 "Types don't
--    match between the anchor and the recursive part"), so both sides CAST to VARCHAR(500).
--    sort_key (zero-padded ids; SQL Server has no LPAD) orders the result as an indented tree.
-- check: org_chart
WITH org AS (
    SELECT emp_id, first_name, 1 AS lvl,
           CAST(first_name AS VARCHAR(500)) AS path,
           CAST(RIGHT('000' + CAST(emp_id AS VARCHAR(10)), 3) AS VARCHAR(500)) AS sort_key
    FROM employees
    WHERE manager_id IS NULL
    UNION ALL
    SELECT e.emp_id, e.first_name, o.lvl + 1,
           CAST(o.path + ' > ' + e.first_name AS VARCHAR(500)),
           CAST(o.sort_key + '/' + RIGHT('000' + CAST(e.emp_id AS VARCHAR(10)), 3) AS VARCHAR(500))
    FROM employees e
    JOIN org o ON e.manager_id = o.emp_id
)
SELECT emp_id, first_name, lvl, path
FROM org
ORDER BY sort_key;

-- 5. Walking UP instead of down: Fatima's chain of managers to the top.
-- check: management_chain
WITH chain AS (
    SELECT emp_id, first_name, manager_id, 0 AS steps_up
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
WITH tree AS (
    SELECT dept_id, dept_name, 0 AS depth, CAST(RIGHT('00' + CAST(dept_id AS VARCHAR(10)), 2) AS VARCHAR(100)) AS sort_key
    FROM departments
    WHERE parent_dept_id IS NULL
    UNION ALL
    SELECT d.dept_id, d.dept_name, t.depth + 1, CAST(t.sort_key + '/' + RIGHT('00' + CAST(d.dept_id AS VARCHAR(10)), 2) AS VARCHAR(100))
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
WITH subtree AS (
    SELECT dept_id AS root_id, dept_id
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
--    (SQL Server 2022 also has GENERATE_SERIES(1, 14) for numbers, which DATEADD turns into days.)
-- check: fill_missing_days
WITH calendar AS (
    SELECT CAST('2025-01-01' AS DATE) AS cal_day
    UNION ALL
    SELECT DATEADD(day, 1, cal_day) FROM calendar WHERE cal_day < '2025-01-14'
)
SELECT c.cal_day,
       COALESCE(s.amount, 0) AS amount,
       CASE WHEN s.amount IS NULL THEN 'missing' ELSE 'reported' END AS status
FROM calendar c
LEFT JOIN daily_sales s ON s.sale_date = c.cal_day AND s.region = 'North'
ORDER BY c.cal_day;

GO
-- 8. Recursion depth. SQL Server stops a recursive CTE after 100 levels by default
--    (error 530), so counting to 200 fails...
-- expect-error
WITH numbers AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 200
)
SELECT COUNT(*) AS how_many, SUM(n) AS total FROM numbers;
GO

-- ...unless the statement raises the limit with OPTION (MAXRECURSION n), at the very end
-- of the outer query. MAXRECURSION 0 means no limit at all (risky: a missing stop
-- condition then runs forever).
-- check: count_to_200
WITH numbers AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 200
)
SELECT COUNT(*) AS how_many, SUM(n) AS total FROM numbers
OPTION (MAXRECURSION 200);

-- 9. Cycles. Bad data can make a hierarchy loop (1 reports to 2, 2 to 3, 3 to 1). The
--    SQL Server has no CYCLE clause (PostgreSQL 14+ and Oracle do), so keep the path of
--    visited nodes as a string, mark the row whose node is already on the path, and stop
--    recursing from it. Without the guard the query fails after 100 levels (error 530).
CREATE TABLE reports_to (emp INT PRIMARY KEY, boss INT NOT NULL);
INSERT INTO reports_to (emp, boss) VALUES (1, 2), (2, 3), (3, 1);

-- check: cycle_detection
WITH walk (node, depth, visited, closes_loop) AS (
    SELECT 1, 0, CAST(',1,' AS VARCHAR(500)), CAST('N' AS CHAR(1))
    UNION ALL
    SELECT r.boss, w.depth + 1,
           CAST(CONCAT(w.visited, r.boss, ',') AS VARCHAR(500)),
           CAST(CASE WHEN w.visited LIKE CONCAT('%,', r.boss, ',%') THEN 'Y' ELSE 'N' END AS CHAR(1))
    FROM walk w
    JOIN reports_to r ON r.emp = w.node
    WHERE w.closes_loop = 'N'
)
SELECT node, depth, closes_loop
FROM walk
ORDER BY depth;
