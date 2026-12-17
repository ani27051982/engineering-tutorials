-- Aggregates: COUNT, SUM, AVG, MIN, MAX, GROUP BY, HAVING, ROLLUP, string aggregation (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/aggregates DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- An aggregate function turns many rows into one value. GROUP BY decides which rows go
-- together (one output row per group); HAVING filters the groups afterwards. Aggregates
-- skip NULLs, which is the source of most surprises in this lesson.

-- 1. Three different counts. COUNT(*) counts rows; COUNT(col) counts non-NULL values
--    (Hugo has no dept_id, Asha no manager); COUNT(DISTINCT col) counts different values.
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

-- Every selected column must be grouped or aggregated: which first_name would a whole
-- department show? Oracle raises ORA-00979 "not a GROUP BY expression".
-- expect-error
SELECT dept_id, first_name, COUNT(*) FROM employees GROUP BY dept_id;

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

-- An aggregate cannot go in WHERE: the groups do not exist yet when WHERE runs.
-- expect-error
SELECT dept_id FROM employees WHERE COUNT(*) > 2 GROUP BY dept_id;

-- 5. Grouping by an expression. Repeat the expression in GROUP BY: Oracle accepts the
--    alias (GROUP BY order_year) only since 23ai, SQL Server never.
-- check: group_by_year
SELECT EXTRACT(YEAR FROM order_date) AS order_year, COUNT(*) AS orders
FROM orders
GROUP BY EXTRACT(YEAR FROM order_date)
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
SELECT EXTRACT(YEAR FROM order_date)                       AS order_year,
       COUNT(*)                                            AS all_orders,
       COUNT(CASE WHEN status = 'delivered' THEN 1 END)    AS delivered,
       SUM(CASE WHEN status = 'cancelled' THEN 1 ELSE 0 END) AS cancelled
FROM orders
GROUP BY EXTRACT(YEAR FROM order_date)
ORDER BY order_year;

-- 7. NULLs in aggregates. AVG ignores NULL scores: (4 + 5 + 3) / 3 = 4, not 12 / 5.
--    If a missing answer should count as 0, say so with COALESCE.
CREATE TABLE survey (respondent NUMBER(10) PRIMARY KEY, score NUMBER(10));
INSERT INTO survey (respondent, score) VALUES (1, 4), (2, NULL), (3, 5), (4, NULL), (5, 3);

-- check: nulls_are_skipped
SELECT COUNT(*)                             AS respondents,
       COUNT(score)                         AS answered,
       SUM(score)                           AS total,
       ROUND(AVG(score), 2)                 AS avg_of_answers,
       ROUND(AVG(COALESCE(score, 0)), 2)    AS avg_missing_as_zero
FROM survey;

-- Over no rows at all, COUNT is 0 but SUM, AVG, MIN and MAX are NULL (Legal has nobody).
-- COALESCE(SUM(...), 0) when a report needs a zero.
-- check: aggregates_of_nothing
SELECT COUNT(*) AS employees, SUM(salary) AS salary_bill, MAX(salary) AS top_salary,
       COALESCE(SUM(salary), 0) AS salary_bill_or_zero
FROM employees
WHERE dept_id = 8;

-- 8. AVG of an INTEGER column. PostgreSQL, MySQL and Oracle return the exact mean (1.84);
--    SQL Server returns an INT and truncates it to 1 (expected.sqlserver.json).
--    Casting first gives 1.84 everywhere.
-- check: avg_of_integers
SELECT AVG(quantity)                                  AS native_avg,
       ROUND(AVG(CAST(quantity AS DECIMAL(10,2))), 2) AS portable_avg
FROM order_items;

-- 9. ROLLUP adds subtotal rows: per year and category, a subtotal per year, and a grand
--    total. In those extra rows the rolled-up column is NULL; GROUPING(col) is 1 there,
--    which tells a subtotal NULL from a real NULL and makes good labels.
-- check: rollup_year_category
SELECT EXTRACT(YEAR FROM o.order_date) AS order_year,
       CASE WHEN GROUPING(p.category) = 1 THEN 'All categories' ELSE p.category END AS category,
       SUM(oi.quantity * oi.unit_price) AS revenue
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled'
GROUP BY ROLLUP (EXTRACT(YEAR FROM o.order_date), p.category)
ORDER BY GROUPING(EXTRACT(YEAR FROM o.order_date)), order_year,
         GROUPING(p.category), category;

-- 10. GROUPING SETS lists exactly the groupings you want in one query: here totals per
--     category and totals per year (no detail rows, no grand total).
-- check: grouping_sets
SELECT EXTRACT(YEAR FROM o.order_date) AS order_year,
       p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled'
GROUP BY GROUPING SETS ((p.category), (EXTRACT(YEAR FROM o.order_date)))
ORDER BY GROUPING(p.category), p.category, order_year;

-- 11. CUBE produces every combination: detail, per year, per category, and the grand
--     total (2^2 = 4 groupings).
-- check: cube
SELECT EXTRACT(YEAR FROM o.order_date) AS order_year,
       p.category,
       SUM(oi.quantity * oi.unit_price) AS revenue,
       GROUPING(EXTRACT(YEAR FROM o.order_date)) * 2 + GROUPING(p.category) AS grouping_level
FROM orders o
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.status <> 'cancelled'
GROUP BY CUBE (EXTRACT(YEAR FROM o.order_date), p.category)
ORDER BY grouping_level, order_year, p.category;

-- 12. String aggregation: the names of each department in one comma-separated value.
--     LISTAGG's WITHIN GROUP fixes the order. The result is a VARCHAR2 (4000 bytes by
--     default): add ON OVERFLOW TRUNCATE (12.2+) or it fails with ORA-01489 when too long.
-- check: string_aggregation
SELECT dept_id,
       LISTAGG(first_name, ', ') WITHIN GROUP (ORDER BY first_name) AS team
FROM employees
WHERE dept_id IS NOT NULL
GROUP BY dept_id
ORDER BY dept_id;
