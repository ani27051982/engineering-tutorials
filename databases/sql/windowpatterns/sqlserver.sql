-- Window function patterns: top N per group, latest row, percent of total, duplicates,
-- gaps and islands, resetting running totals, median and percentiles (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/windowpatterns DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- The functions themselves are in ../ranking and ../valuefunctions. This lesson is the
-- handful of recipes that come up again and again in real work and in interviews.
-- One rule explains most of them: window functions are computed AFTER WHERE, GROUP BY
-- and HAVING, so to filter on a window result you compute it in a CTE (or subquery)
-- and filter in the outer query.

-- 1. WHERE cannot see window functions: they do not exist yet when WHERE runs.
--    Some databases (Snowflake, BigQuery, DuckDB, Teradata, and Oracle from 26ai) have
--    QUALIFY for this; PostgreSQL, MySQL and SQL Server do not.
-- expect-error
SELECT first_name, dept_id, salary
FROM employees
WHERE ROW_NUMBER() OVER (PARTITION BY dept_id ORDER BY salary DESC) <= 2;
GO

-- 2. Top N per group: the two best-paid employees of every department.
--    ROW_NUMBER in a CTE, filter outside. emp_id is the tie-breaker, so Priya and Arjun
--    (both 120000 in department 6) do not swap places between runs.
-- check: top2_per_department
WITH ranked AS (
    SELECT dept_id, first_name, salary,
           ROW_NUMBER() OVER (PARTITION BY dept_id ORDER BY salary DESC, emp_id) AS rn
    FROM employees
    WHERE dept_id IS NOT NULL
)
SELECT dept_id, first_name, salary, rn
FROM ranked
WHERE rn <= 2
ORDER BY dept_id, rn;

-- 3. Top N WITH TIES: swap ROW_NUMBER for RANK and every employee tied at the cut-off
--    stays in (department 6 now returns three people).
-- check: top2_with_ties
WITH ranked AS (
    SELECT dept_id, first_name, salary,
           RANK() OVER (PARTITION BY dept_id ORDER BY salary DESC) AS rnk
    FROM employees
    WHERE dept_id IN (6, 7)
)
SELECT dept_id, first_name, salary, rnk
FROM ranked
WHERE rnk <= 2
ORDER BY dept_id, rnk, first_name;

-- 4. The other top-N-per-group idiom: CROSS APPLY runs a subquery once per outer row,
--    with TOP (n) ... ORDER BY inside (SQL Server's lateral join; OUTER APPLY keeps
--    departments with no employees). With an index on (dept_id, salary DESC, emp_id),
--    the exact ORDER BY, it reads only N rows per group, which wins when groups are large
--    and N is small. An index without emp_id does not give the full order, so it sorts.
-- check: top2_lateral
SELECT d.dept_id, t.first_name, t.salary
FROM departments d
CROSS APPLY (
    SELECT TOP (2) e.first_name, e.salary
    FROM employees e
    WHERE e.dept_id = d.dept_id
    ORDER BY e.salary DESC, e.emp_id
) t
ORDER BY d.dept_id, t.salary DESC, t.first_name;

-- 5. Latest record per key: the most recent order of every customer (top 1 per group).
--    order_id DESC breaks a tie if a customer ever orders twice on the same day.
--    (SELECT TOP (1) WITH TIES ... ORDER BY ROW_NUMBER() OVER (...) does the same without
--    a CTE, but it is harder to read and to extend to "top 3".)
-- check: latest_order_per_customer
WITH ranked AS (
    SELECT customer_id, order_id, order_date, status,
           ROW_NUMBER() OVER (PARTITION BY customer_id ORDER BY order_date DESC, order_id DESC) AS rn
    FROM orders
)
SELECT customer_id, order_id, order_date, status
FROM ranked
WHERE rn = 1
ORDER BY customer_id;

-- 6. Percent of total. A window over an aggregate: SUM(SUM(x)) OVER () is the grand
--    total of the grouped rows, so each category can be divided by it without a second
--    query. PARTITION BY gives the share inside a group instead of the whole.
-- check: category_share
SELECT p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue,
       ROUND(100.0 * SUM(oi.quantity * oi.unit_price)
                   / SUM(SUM(oi.quantity * oi.unit_price)) OVER (), 1) AS pct_of_total
FROM order_items oi
JOIN products p ON p.product_id = oi.product_id
GROUP BY p.category
ORDER BY revenue DESC;

-- check: product_share_in_category
SELECT p.category,
       p.product_name,
       SUM(oi.quantity * oi.unit_price) AS revenue,
       ROUND(100.0 * SUM(oi.quantity * oi.unit_price)
                   / SUM(SUM(oi.quantity * oi.unit_price)) OVER (PARTITION BY p.category), 1) AS pct_of_category
FROM order_items oi
JOIN products p ON p.product_id = oi.product_id
WHERE p.category = 'Electronics'
GROUP BY p.category, p.product_name
ORDER BY revenue DESC, p.product_name;

-- 7. Finding and deleting duplicates. A sign-up form saved the same email several times.
--    Number the rows of each email (keep the oldest, the lowest id) and delete rn > 1.
CREATE TABLE contacts (
    contact_id INTEGER PRIMARY KEY,
    email      VARCHAR(100) NOT NULL,
    full_name  VARCHAR(100) NOT NULL
);
INSERT INTO contacts VALUES
    (1, 'asha@example.com',  'Asha Rao'),
    (2, 'tom@example.com',   'Tom Baker'),
    (3, 'asha@example.com',  'Asha R.'),
    (4, 'nina@example.com',  'Nina Patel'),
    (5, 'tom@example.com',   'Thomas Baker'),
    (6, 'asha@example.com',  'A. Rao');

-- Which emails are duplicated, and how often? Plain GROUP BY ... HAVING answers that.
-- check: duplicate_emails
SELECT email, COUNT(*) AS copies, MIN(contact_id) AS keep_id
FROM contacts
GROUP BY email
HAVING COUNT(*) > 1
ORDER BY email;

-- Which ROWS are the extra copies? ROW_NUMBER keeps the whole row, which GROUP BY cannot.
-- check: duplicate_rows
SELECT contact_id, email, full_name
FROM (
    SELECT contact_id, email, full_name,
           ROW_NUMBER() OVER (PARTITION BY email ORDER BY contact_id) AS rn
    FROM contacts
) numbered
WHERE rn > 1
ORDER BY contact_id;

-- Delete them. SQL Server can delete THROUGH a CTE over one table: the rows the CTE
-- returns are removed from the base table. This also works when there is no key at all
-- (exact duplicate rows), which is the hard case in the other databases.
WITH numbered AS (
    SELECT contact_id,
           ROW_NUMBER() OVER (PARTITION BY email ORDER BY contact_id) AS rn
    FROM contacts
)
DELETE FROM numbered
WHERE rn > 1;

-- check: after_dedupe
SELECT contact_id, email, full_name FROM contacts ORDER BY contact_id;

-- 8. Gaps and islands. North has no sales on 4, 5 and 9 January. Consecutive dates minus
--    their row number give the SAME date for every day of an unbroken run ("island");
--    a missing day shifts the result. In SQL Server date arithmetic is DATEADD(day, n, d).
-- check: islands
WITH numbered AS (
    SELECT sale_date, amount,
           DATEADD(day, -ROW_NUMBER() OVER (ORDER BY sale_date), sale_date) AS island
    FROM daily_sales
    WHERE region = 'North'
)
SELECT MIN(sale_date) AS first_day,
       MAX(sale_date) AS last_day,
       COUNT(*)       AS days,
       SUM(amount)    AS total
FROM numbered
GROUP BY island
ORDER BY first_day;

-- The gaps are the other side of the same coin: wherever the next date is more than
-- one day ahead, the days in between are missing.
-- check: gaps
SELECT DATEADD(day, 1, sale_date)          AS gap_start,
       DATEADD(day, -1, next_date)          AS gap_end,
       DATEDIFF(day, sale_date, next_date) - 1 AS missing_days
FROM (
    SELECT sale_date, LEAD(sale_date) OVER (ORDER BY sale_date) AS next_date
    FROM daily_sales
    WHERE region = 'North'
) d
WHERE DATEDIFF(day, sale_date, next_date) > 1
ORDER BY gap_start;

-- 9. A running total that resets per group: PARTITION BY is the reset. ROWS (not the
--    default RANGE) makes it a true row-by-row running sum.
-- check: running_total_per_region
SELECT region,
       sale_date,
       amount,
       SUM(amount) OVER (PARTITION BY region ORDER BY sale_date ROWS UNBOUNDED PRECEDING) AS running_total
FROM daily_sales
WHERE sale_date <= '2025-01-04'
ORDER BY region, sale_date;

-- The reset can be any computed group: here the total restarts after every gap, by
-- partitioning on the island key from pattern 8.
-- check: running_total_per_island
WITH numbered AS (
    SELECT sale_date, amount,
           DATEADD(day, -ROW_NUMBER() OVER (ORDER BY sale_date), sale_date) AS island
    FROM daily_sales
    WHERE region = 'North'
)
SELECT sale_date,
       amount,
       SUM(amount) OVER (PARTITION BY island ORDER BY sale_date ROWS UNBOUNDED PRECEDING) AS streak_total
FROM numbered
WHERE sale_date <= '2025-01-10'
ORDER BY sale_date;

-- 10. Median and percentiles. PERCENTILE_CONT interpolates between the two middle rows,
--     PERCENTILE_DISC returns an actual value from the data. In SQL Server they exist
--     ONLY as window functions (OVER is required), so every row of the group gets the
--     same value and DISTINCT folds them to one row per group. (Plain GROUP BY with
--     PERCENTILE_CONT is an error here; it is the PostgreSQL form.)
-- check: median_by_department
SELECT DISTINCT dept_id,
       COUNT(*) OVER (PARTITION BY dept_id) AS employees,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY salary) OVER (PARTITION BY dept_id) AS median_salary
FROM employees
WHERE dept_id IS NOT NULL
ORDER BY dept_id;

-- check: salary_percentiles
SELECT DISTINCT
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY salary) OVER () AS p50,
       PERCENTILE_CONT(0.9) WITHIN GROUP (ORDER BY salary) OVER () AS p90_cont,
       PERCENTILE_DISC(0.9) WITHIN GROUP (ORDER BY salary) OVER () AS p90_disc
FROM employees;
