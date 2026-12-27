-- Window function patterns: top N per group, latest row, percent of total, duplicates,
-- gaps and islands, resetting running totals, median and percentiles (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/windowpatterns DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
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

-- 4. The other top-N-per-group idiom: a LATERAL derived table (MySQL 8.0.14+) runs once
--    per outer row, with ORDER BY ... LIMIT inside. That wins when groups are large and
--    N is small, but only if an index lets it stop after N rows: MySQL 8.4 does so with an
--    index on (dept_id, salary DESC, emp_id) and dept_id as the first ORDER BY column
--    (ORDER BY e.dept_id, e.salary DESC, e.emp_id). Without that extra column it reads and
--    sorts the whole group every time.
-- check: top2_lateral
SELECT d.dept_id, t.first_name, t.salary
FROM departments d
CROSS JOIN LATERAL (
    SELECT e.first_name, e.salary
    FROM employees e
    WHERE e.dept_id = d.dept_id
    ORDER BY e.salary DESC, e.emp_id
    LIMIT 2
) t
ORDER BY d.dept_id, t.salary DESC, t.first_name;

-- 5. Latest record per key: the most recent order of every customer (top 1 per group).
--    order_id DESC breaks a tie if a customer ever orders twice on the same day.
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

-- Delete them by key. MySQL normally refuses a subquery on the table being deleted from
-- (error 1093), but a derived table that holds a window function is materialised first,
-- so this works. MySQL has no hidden row id: without a key, copy the distinct rows to a
-- new table instead.
DELETE FROM contacts
WHERE contact_id IN (
    SELECT contact_id
    FROM (SELECT contact_id,
                 ROW_NUMBER() OVER (PARTITION BY email ORDER BY contact_id) AS rn
          FROM contacts) numbered
    WHERE rn > 1
);

-- check: after_dedupe
SELECT contact_id, email, full_name FROM contacts ORDER BY contact_id;

-- 8. Gaps and islands. North has no sales on 4, 5 and 9 January. Consecutive dates minus
--    their row number give the SAME date for every day of an unbroken run ("island");
--    a missing day shifts the result. In MySQL subtract days with DATE_SUB(... INTERVAL n
--    DAY); date - number would do integer arithmetic on 20250103.
-- check: islands
WITH numbered AS (
    SELECT sale_date, amount,
           DATE_SUB(sale_date, INTERVAL ROW_NUMBER() OVER (ORDER BY sale_date) DAY) AS island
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
SELECT DATE_ADD(sale_date, INTERVAL 1 DAY) AS gap_start,
       DATE_SUB(next_date, INTERVAL 1 DAY) AS gap_end,
       DATEDIFF(next_date, sale_date) - 1  AS missing_days
FROM (
    SELECT sale_date, LEAD(sale_date) OVER (ORDER BY sale_date) AS next_date
    FROM daily_sales
    WHERE region = 'North'
) d
WHERE DATEDIFF(next_date, sale_date) > 1
ORDER BY gap_start;

-- 9. A running total that resets per group: PARTITION BY is the reset. ROWS (not the
--    default RANGE) makes it a true row-by-row running sum.
-- check: running_total_per_region
SELECT region,
       sale_date,
       amount,
       SUM(amount) OVER (PARTITION BY region ORDER BY sale_date ROWS UNBOUNDED PRECEDING) AS running_total
FROM daily_sales
WHERE sale_date <= DATE '2025-01-04'
ORDER BY region, sale_date;

-- The reset can be any computed group: here the total restarts after every gap, by
-- partitioning on the island key from pattern 8.
-- check: running_total_per_island
WITH numbered AS (
    SELECT sale_date, amount,
           DATE_SUB(sale_date, INTERVAL ROW_NUMBER() OVER (ORDER BY sale_date) DAY) AS island
    FROM daily_sales
    WHERE region = 'North'
)
SELECT sale_date,
       amount,
       SUM(amount) OVER (PARTITION BY island ORDER BY sale_date ROWS UNBOUNDED PRECEDING) AS streak_total
FROM numbered
WHERE sale_date <= DATE '2025-01-10'
ORDER BY sale_date;

-- 10. Median and percentiles. MySQL has no PERCENTILE_CONT, PERCENTILE_DISC or MEDIAN,
--     so build them from window functions. Median: number the rows of each group and
--     count them; the middle row(s) are positions FLOOR((n+1)/2) and CEIL((n+1)/2)
--     (the same row when n is odd), and their AVG is the median.
-- check: median_by_department
WITH numbered AS (
    SELECT dept_id, salary,
           ROW_NUMBER() OVER (PARTITION BY dept_id ORDER BY salary) AS rn,
           COUNT(*)     OVER (PARTITION BY dept_id)                 AS n
    FROM employees
    WHERE dept_id IS NOT NULL
)
SELECT dept_id,
       MAX(n)      AS employees,
       AVG(salary) AS median_salary
FROM numbered
WHERE rn IN (FLOOR((n + 1) / 2), CEIL((n + 1) / 2))
GROUP BY dept_id
ORDER BY dept_id;

--     Any percentile p the way PERCENTILE_CONT does it: the position is 1 + p * (n - 1);
--     take the value at FLOOR(position) and add the fraction of the step to the next
--     value. PERCENTILE_DISC(p) is simpler: the first value whose CUME_DIST reaches p.
-- check: salary_percentiles
WITH numbered AS (
    SELECT salary,
           ROW_NUMBER() OVER (ORDER BY salary) AS rn,
           COUNT(*)     OVER ()                AS n,
           CUME_DIST()  OVER (ORDER BY salary) AS cd
    FROM employees
), cont AS (
    SELECT p,
           MAX(CASE WHEN rn = FLOOR(1 + p * (n - 1)) THEN salary END) AS lo,
           MAX(CASE WHEN rn = CEIL(1 + p * (n - 1))  THEN salary END) AS hi,
           MAX(1 + p * (n - 1)) - MAX(FLOOR(1 + p * (n - 1)))        AS frac
    FROM numbered
    CROSS JOIN (SELECT 0.5 AS p UNION ALL SELECT 0.9) ps
    GROUP BY p
)
SELECT (SELECT lo + frac * (hi - lo) FROM cont WHERE p = 0.5) AS p50,
       (SELECT lo + frac * (hi - lo) FROM cont WHERE p = 0.9) AS p90_cont,
       (SELECT MIN(salary) FROM numbered WHERE cd >= 0.9)     AS p90_disc;
