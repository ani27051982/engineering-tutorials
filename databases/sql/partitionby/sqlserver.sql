-- PARTITION BY and window frames: aggregates over a window, running totals, moving averages (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/partitionby DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--          Each statement marked expect-error sits in its own GO batch, because some
--          errors (conversions, compile errors) abort the rest of a batch.
--
-- An aggregate with OVER (...) is a window function: it computes the aggregate over a set of
-- rows related to the current row, and KEEPS every row. PARTITION BY splits the rows into
-- groups (like GROUP BY, without collapsing them); ORDER BY inside OVER orders each
-- partition; the FRAME (ROWS or RANGE BETWEEN ...) picks which rows of the partition count
-- for the current row. The frame is where the surprises are.

-- 1. GROUP BY collapses each department into one row...
-- check: group_by_collapses
SELECT dept_id, COUNT(*) AS headcount, ROUND(AVG(salary), 2) AS avg_salary
FROM employees
WHERE dept_id IN (6, 7)
GROUP BY dept_id
ORDER BY dept_id;

-- ...PARTITION BY keeps every employee and puts the department figures next to each one,
-- so you can compare a row with its group in the same query.
-- check: partition_by_keeps_rows
SELECT emp_id,
       first_name,
       dept_id,
       salary,
       COUNT(*)              OVER (PARTITION BY dept_id) AS headcount,
       ROUND(AVG(salary)     OVER (PARTITION BY dept_id), 2) AS dept_avg,
       salary - MAX(salary)  OVER (PARTITION BY dept_id) AS below_dept_top,
       MIN(salary)           OVER ()                     AS company_min
FROM employees
WHERE dept_id IN (6, 7)
ORDER BY dept_id, emp_id;

-- 2. Share of a group's total: each person's percentage of their department's salary bill.
--    OVER () with nothing inside is the whole result (here, both departments).
-- check: share_of_total
SELECT emp_id,
       dept_id,
       salary,
       ROUND(100 * salary / SUM(salary) OVER (PARTITION BY dept_id), 2) AS pct_of_dept,
       ROUND(100 * salary / SUM(salary) OVER (), 2)                     AS pct_of_both_depts
FROM employees
WHERE dept_id IN (6, 7)
ORDER BY dept_id, emp_id;

-- 3. A running total: ORDER BY inside OVER, and a frame from the partition's first row to
--    the current row. Each region restarts at its own first day.
-- check: running_total
SELECT region,
       sale_date,
       amount,
       SUM(amount) OVER (PARTITION BY region ORDER BY sale_date
                         ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS running_total
FROM daily_sales
WHERE sale_date <= '2025-01-07'
ORDER BY region, sale_date;

-- 4. ROWS versus RANGE, and the default frame. In department 6, Sara and Fatima both earn
--    95000 and Priya and Arjun both 120000.
--    * No ORDER BY in OVER: the frame is the whole partition (every row gets 580000).
--    * ORDER BY but no frame: the DEFAULT frame is RANGE BETWEEN UNBOUNDED PRECEDING AND
--      CURRENT ROW. RANGE treats rows with the same ORDER BY value (peers) as one step, so
--      tied rows get the same "running" total and it jumps by two salaries at once.
--    * ROWS counts physical rows: a true running total. It needs a unique ORDER BY
--      (salary, emp_id), or the order of tied rows, and so the totals, are arbitrary.
-- check: rows_vs_range
SELECT emp_id,
       first_name,
       salary,
       SUM(salary) OVER (PARTITION BY dept_id)                     AS no_order_by,
       SUM(salary) OVER (PARTITION BY dept_id ORDER BY salary)     AS default_range,
       SUM(salary) OVER (PARTITION BY dept_id ORDER BY salary, emp_id
                         ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS explicit_rows
FROM employees
WHERE dept_id = 6
ORDER BY salary, emp_id;

GO
-- 5. Moving averages over 3 days. North has no rows for 4, 5 and 9 January, and the two
--    frames disagree right after those gaps:
--    * ROWS BETWEEN 2 PRECEDING: the last 3 ROWS, even if they span 5 calendar days
--      (on 6 January: 2, 3 and 6 January).
--    * "the last 3 calendar days": the rows whose DATE is within the last 3 days (on
--      6 January only 6 January itself; 4 and 5 are missing).
--    The first two rows average fewer than 3 values: the frame is just shorter there.
--    SQL Server's RANGE frames only accept UNBOUNDED PRECEDING, CURRENT ROW and UNBOUNDED
--    FOLLOWING, never an offset:
-- expect-error
SELECT sale_date, AVG(amount) OVER (ORDER BY sale_date RANGE BETWEEN 2 PRECEDING AND CURRENT ROW) AS avg_last_3_days
FROM daily_sales
WHERE region = 'North';
GO

-- So the calendar-day average is a correlated subquery (or fill the missing days first, see
-- the ctes lesson, and then ROWS BETWEEN 2 PRECEDING is the same as 3 days).
-- check: moving_average
SELECT s.sale_date,
       s.amount,
       ROUND(AVG(s.amount) OVER (ORDER BY s.sale_date
                                 ROWS BETWEEN 2 PRECEDING AND CURRENT ROW), 2) AS avg_last_3_rows,
       (SELECT ROUND(AVG(p.amount), 2)
        FROM daily_sales p
        WHERE p.region = s.region
          AND p.sale_date BETWEEN DATEADD(day, -2, s.sale_date) AND s.sale_date) AS avg_last_3_days
FROM daily_sales s
WHERE s.region = 'North'
ORDER BY s.sale_date;

-- 6. A frame can also look ahead. In PostgreSQL, MySQL and Oracle, RANGE with a number
--    works on numeric columns ("salary within 10000 either side"). SQL Server needs a
--    correlated subquery for that: how many colleagues earn within 10000 of each person
--    (themselves included).
-- check: range_numeric_offset
SELECT e.emp_id,
       e.first_name,
       e.salary,
       (SELECT COUNT(*)
        FROM employees c
        WHERE c.dept_id IN (6, 7)
          AND c.salary BETWEEN e.salary - 10000 AND e.salary + 10000) AS within_10000
FROM employees e
WHERE e.dept_id IN (6, 7)
ORDER BY e.salary, e.emp_id;

GO
-- 7. Window functions run AFTER WHERE, GROUP BY and HAVING, so they cannot be used in WHERE.
-- expect-error
SELECT emp_id FROM employees WHERE salary > AVG(salary) OVER (PARTITION BY dept_id);
GO

-- Compute in a subquery (or CTE) and filter outside: people above their department's average.
-- check: filter_on_window_result
SELECT emp_id, first_name, dept_id, salary, dept_avg
FROM (SELECT emp_id, first_name, dept_id, salary,
             ROUND(AVG(salary) OVER (PARTITION BY dept_id), 2) AS dept_avg
      FROM employees
      WHERE dept_id IS NOT NULL) t
WHERE salary > dept_avg
ORDER BY dept_id, emp_id;

-- 8. A window function may wrap an aggregate: GROUP BY first makes one row per region,
--    then SUM(SUM(...)) OVER () adds the groups up for a percentage of all sales.
-- check: window_over_group_by
SELECT region,
       SUM(amount) AS region_total,
       ROUND(100 * SUM(amount) / SUM(SUM(amount)) OVER (), 2) AS pct_of_all_sales
FROM daily_sales
GROUP BY region
ORDER BY region;

-- 9. A named window (WINDOW clause, SQL Server 2022 with compatibility level 160) writes a
--    window once and reuses it.
-- check: named_window
SELECT region,
       sale_date,
       amount,
       MIN(amount) OVER w AS lowest_so_far,
       MAX(amount) OVER w AS highest_so_far
FROM daily_sales
WHERE sale_date <= '2025-01-05'
WINDOW w AS (PARTITION BY region ORDER BY sale_date ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW)
ORDER BY region, sale_date;
