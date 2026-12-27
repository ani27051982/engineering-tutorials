-- Aggregates: COUNT, SUM, AVG, MIN, MAX, GROUP BY, HAVING, ROLLUP, string aggregation (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/aggregates DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--          Each statement marked expect-error sits in its own GO batch, because some
--          errors (conversions, compile errors) abort the rest of a batch.
--
-- An aggregate function turns many rows into one value. GROUP BY decides which rows go
-- together (one output row per group); HAVING filters the groups afterwards. Aggregates
-- skip NULLs, which is the source of most surprises in this lesson.

-- 1. Three different counts. COUNT(*) counts rows; COUNT(col) counts non-NULL values
--    (Hugo has no dept_id, Asha no manager); COUNT(DISTINCT col) counts different values.
--    COUNT returns INT; use COUNT_BIG past 2.1 billion rows. SUM of an INT column is an INT
--    too and fails with an overflow error past that size: SUM(CAST(col AS BIGINT)).
-- check: count_variants
SELECT COUNT(*)                AS all_rows,
       COUNT(dept_id)          AS with_dept,
       COUNT(DISTINCT dept_id) AS different_depts,
       COUNT(manager_id)       AS with_manager
FROM employees;

-- 2. SUM, AVG, MIN, MAX over the whole table: no GROUP BY means one group of all rows.
--    ROUND the average: the number of decimals AVG returns differs per database.
-- check: whole_table_aggregates
SELECT SUM(salary)           AS total_salary,
       ROUND(AVG(salary), 2) AS avg_salary,
       MIN(salary)           AS lowest,
       MAX(salary)           AS highest,
       MIN(hire_date)        AS first_hire,
       MAX(last_name)        AS last_name_alphabetically
FROM employees;

-- 3. GROUP BY: one row per department. NULL forms its own group (Hugo); sort it last
--    in a way that works in every database.
-- check: group_by_department
SELECT dept_id,
       COUNT(*)              AS employees,
       SUM(salary)           AS salary_bill,
       ROUND(AVG(salary), 2) AS avg_salary
FROM employees
GROUP BY dept_id
ORDER BY CASE WHEN dept_id IS NULL THEN 1 ELSE 0 END, dept_id;

GO
-- Every selected column must be grouped or aggregated: which first_name would a whole
-- department show? SQL Server raises error 8120.
-- expect-error
SELECT dept_id, first_name, COUNT(*) FROM employees GROUP BY dept_id;
GO

-- 4. WHERE filters ROWS before grouping; HAVING filters GROUPS after. Departments with at
--    least two people earning over 90000: the salary test is per row (WHERE), the
--    "at least two" test is per group (HAVING).
-- check: where_and_having
SELECT dept_id, COUNT(*) AS well_paid
FROM employees
WHERE salary > 90000
GROUP BY dept_id
HAVING COUNT(*) >= 2
ORDER BY dept_id;

GO
-- An aggregate cannot go in WHERE: the groups do not exist yet when WHERE runs.
-- expect-error
SELECT dept_id FROM employees WHERE COUNT(*) > 2 GROUP BY dept_id;
GO

-- 5. Grouping by an expression. SQL Server never accepts the alias in GROUP BY (it is
--    computed later, in SELECT): repeat the expression. ORDER BY may use the alias.
-- check: group_by_year
SELECT YEAR(order_date) AS order_year, COUNT(*) AS orders
FROM orders
GROUP BY YEAR(order_date)
ORDER BY order_year;

-- check: group_by_case
SELECT CASE WHEN salary >= 150000 THEN 'high'
            WHEN salary >= 100000 THEN 'medium'
            ELSE 'standard' END AS band,
       COUNT(*) AS employees,
       MIN(salary) AS from_salary,
       MAX(salary) AS to_salary
FROM employees
GROUP BY CASE WHEN salary >= 150000 THEN 'high'
              WHEN salary >= 100000 THEN 'medium'
              ELSE 'standard' END
ORDER BY MIN(salary);

-- 6. Conditional aggregation: one pass, several counts. A CASE without ELSE yields NULL,
--    which COUNT skips.
-- check: conditional_aggregation
SELECT YEAR(order_date)                       AS order_year,
       COUNT(*)                                            AS all_orders,
       COUNT(CASE WHEN status = 'delivered' THEN 1 END)    AS delivered,
       SUM(CASE WHEN status = 'cancelled' THEN 1 ELSE 0 END) AS cancelled
FROM orders
GROUP BY YEAR(order_date)
ORDER BY order_year;

-- 7. NULLs in aggregates. AVG ignores NULL scores: (4 + 5 + 3) / 3 = 4, not 12 / 5.
--    If a missing answer should count as 0, say so with COALESCE. (SQL Server also prints
--    the warning "Null value is eliminated by an aggregate"; it is informational.)
--    score is INT, so cast before AVG or SQL Server truncates (see step 8).
CREATE TABLE survey (respondent INT PRIMARY KEY, score INT);
INSERT INTO survey (respondent, score) VALUES (1, 4), (2, NULL), (3, 5), (4, NULL), (5, 3);

-- check: nulls_are_skipped
SELECT COUNT(*)                             AS respondents,
       COUNT(score)                         AS answered,
       SUM(score)                           AS total,
       ROUND(AVG(CAST(score AS DECIMAL(10,2))), 2)              AS avg_of_answers,
       ROUND(AVG(CAST(COALESCE(score, 0) AS DECIMAL(10,2))), 2) AS avg_missing_as_zero
FROM survey;

-- Over no rows at all, COUNT is 0 but SUM, AVG, MIN and MAX are NULL (Legal has nobody).
-- COALESCE(SUM(...), 0) when a report needs a zero.
-- check: aggregates_of_nothing
SELECT COUNT(*) AS employees, SUM(salary) AS salary_bill, MAX(salary) AS top_salary,
       COALESCE(SUM(salary), 0) AS salary_bill_or_zero
FROM employees
WHERE dept_id = 8;

-- 8. AVG of an INTEGER column. SQL Server's AVG returns the column's type, so the mean of
--    INT quantities is an INT, truncated to 1 (expected.sqlserver.json); PostgreSQL, MySQL
--    and Oracle return 1.84.
--    Casting first gives 1.84 everywhere.
-- check: avg_of_integers
SELECT AVG(quantity)                                  AS native_avg,
       ROUND(AVG(CAST(quantity AS DECIMAL(10,2))), 2) AS portable_avg
FROM order_items;

-- 9. ROLLUP adds subtotal rows: per year and category, a subtotal per year, and a grand
--    total. In those extra rows the rolled-up column is NULL; GROUPING(col) is 1 there,
--    which tells a subtotal NULL from a real NULL and makes good labels.
-- check: rollup_year_category
SELECT YEAR(o.order_date) AS order_year,
       CASE WHEN GROUPING(p.category) = 1 THEN 'All categories' ELSE p.category END AS category,
       SUM(oi.quantity * oi.unit_price) AS revenue
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled'
GROUP BY ROLLUP (YEAR(o.order_date), p.category)
ORDER BY GROUPING(YEAR(o.order_date)), order_year,
         GROUPING(p.category), category;

-- 10. GROUPING SETS lists exactly the groupings you want in one query: here totals per
--     category and totals per year (no detail rows, no grand total).
-- check: grouping_sets
SELECT YEAR(o.order_date) AS order_year,
       p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled'
GROUP BY GROUPING SETS ((p.category), (YEAR(o.order_date)))
ORDER BY GROUPING(p.category), p.category, order_year;

-- 11. CUBE produces every combination: detail, per year, per category, and the grand
--     total (2^2 = 4 groupings).
-- check: cube
SELECT YEAR(o.order_date) AS order_year,
       p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue,
       GROUPING(YEAR(o.order_date)) * 2 + GROUPING(p.category) AS grouping_level
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled'
GROUP BY CUBE (YEAR(o.order_date), p.category)
ORDER BY grouping_level, order_year, p.category;

-- 12. String aggregation: the names of each department in one comma-separated value.
--     STRING_AGG needs SQL Server 2017+; WITHIN GROUP fixes the order. Before 2017 the
--     idiom was FOR XML PATH('') with STUFF.
-- check: string_aggregation
SELECT dept_id,
       STRING_AGG(first_name, ', ') WITHIN GROUP (ORDER BY first_name) AS team
FROM employees
WHERE dept_id IS NOT NULL
GROUP BY dept_id
ORDER BY dept_id;
