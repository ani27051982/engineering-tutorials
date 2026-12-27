-- Querying a table: SELECT, WHERE, ORDER BY, DISTINCT, LIMIT, CASE, COALESCE (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/querying DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- What it teaches: filtering rows (AND/OR precedence, IN, BETWEEN, LIKE with an escape
-- character, IS NULL and three-valued logic), sorting (where NULLs go), removing duplicates,
-- taking the first N rows or a page of rows, CASE, COALESCE/NULLIF, and the everyday string
-- and date functions. Uses the shared sample data (employees, customers, orders, products).

-- 1. AND binds tighter than OR. This reads as: dept 6, OR (dept 7 AND salary > 100000).
-- check: and_before_or
SELECT emp_id, first_name, dept_id, salary
FROM employees
WHERE dept_id = 6 OR dept_id = 7 AND salary > 100000
ORDER BY emp_id;

-- With parentheses it means what it probably should: (dept 6 or 7) AND salary > 100000.
-- check: with_parentheses
SELECT emp_id, first_name, dept_id, salary
FROM employees
WHERE (dept_id = 6 OR dept_id = 7) AND salary > 100000
ORDER BY emp_id;

-- 2. IN is a list of ORs; BETWEEN includes BOTH ends (here 2019-01-01 and 2019-12-31).
-- check: in_and_between
SELECT emp_id, first_name, job_title, hire_date
FROM employees
WHERE job_title IN ('Senior Engineer', 'Marketing Lead', 'Account Executive')
  AND hire_date BETWEEN DATE '2019-01-01' AND DATE '2019-12-31'
ORDER BY hire_date, emp_id;

-- 3. LIKE: % is any run of characters, _ is exactly one character.
-- check: like_wildcards
SELECT product_id, product_name
FROM products
WHERE product_name LIKE '%Desk%' OR product_name LIKE 'USB-_ Hub'
ORDER BY product_id;

-- To search for a literal % or _, declare an escape character. '!' works the same in all
-- four databases (a backslash needs doubling in MySQL string literals).
CREATE TABLE promo_codes (code VARCHAR(20) PRIMARY KEY, note VARCHAR(40));
INSERT INTO promo_codes (code, note) VALUES ('SALE_2025', 'underscore'), ('SALEX2025', 'letter X'),
                                            ('50%OFF', 'percent sign'), ('50OFF', 'no percent');

-- Unescaped, _ matches any character, so both SALE codes match; escaped, only the real one.
-- check: like_escape
SELECT code,
       CASE WHEN code LIKE 'SALE_2025' THEN 'yes' ELSE 'no' END              AS matches_unescaped,
       CASE WHEN code LIKE 'SALE!_2025' ESCAPE '!' THEN 'yes' ELSE 'no' END  AS matches_escaped,
       CASE WHEN code LIKE '%!%%' ESCAPE '!' THEN 'yes' ELSE 'no' END        AS contains_percent
FROM promo_codes
ORDER BY note;

-- With the default collation utf8mb4_0900_ai_ci ("ai_ci": accent- and case-insensitive),
-- LIKE 'a%' also finds Asha, Arjun and Anita (expected.mysql.json); PostgreSQL and Oracle
-- return no rows. Use a _cs or _bin collation (or COLLATE in the query) to match case.
-- check: like_case_sensitivity
SELECT emp_id, first_name FROM employees WHERE first_name LIKE 'a%' ORDER BY emp_id;

-- LOWER() on the column gives the same answer everywhere (but stops a plain index on
-- first_name from being used; see the indexes lesson for expression indexes).
-- check: like_lowercase
SELECT emp_id, first_name FROM employees WHERE LOWER(first_name) LIKE 'a%' ORDER BY emp_id;

-- 4. NULL means "unknown", so comparisons with it are neither true nor false but UNKNOWN,
--    and WHERE keeps only TRUE rows. "= NULL" therefore matches nothing; use IS NULL.
-- check: equals_null_vs_is_null
SELECT (SELECT COUNT(*) FROM employees WHERE manager_id = NULL)  AS equals_null,
       (SELECT COUNT(*) FROM employees WHERE manager_id IS NULL) AS is_null;

-- The trap in practice: "not in department 6" silently drops Hugo, whose dept_id is NULL
-- (NULL <> 6 is UNKNOWN). 20 employees, 5 in dept 6, but only 14 rows come back.
-- check: not_equal_drops_nulls
SELECT COUNT(*)                                              AS all_employees,
       SUM(CASE WHEN dept_id = 6 THEN 1 ELSE 0 END)          AS in_dept_6,
       SUM(CASE WHEN dept_id <> 6 THEN 1 ELSE 0 END)         AS not_6_naive,
       SUM(CASE WHEN dept_id <> 6 OR dept_id IS NULL THEN 1 ELSE 0 END) AS not_6_with_nulls
FROM employees;

-- 5. ORDER BY and NULLs: MySQL and SQL Server sort NULL as the SMALLEST value, so Hugo
--    (no dept) comes first when ascending (expected.mysql.json); PostgreSQL and Oracle put
--    NULL last.
-- check: nulls_default_order
SELECT emp_id, first_name, dept_id
FROM employees
WHERE salary < 80000
ORDER BY dept_id;

-- MySQL has no NULLS FIRST / NULLS LAST. NULLs already come first when ascending; to be
-- explicit, sort on the boolean "dept_id IS NULL" (1 for NULL) descending first.
-- check: nulls_first_explicit
SELECT emp_id, first_name, dept_id
FROM employees
WHERE salary < 80000
ORDER BY dept_id IS NULL DESC, dept_id;

-- The portable way: sort on "is it NULL?" first. Same result in all four databases.
-- check: nulls_last_portable
SELECT emp_id, first_name, dept_id
FROM employees
WHERE salary < 80000
ORDER BY CASE WHEN dept_id IS NULL THEN 1 ELSE 0 END, dept_id;

-- 6. DISTINCT removes duplicate ROWS (all selected columns together), not duplicate values
--    of the first column: 20 employees have 15 different job titles, but 17 different
--    (department, job title) pairs, because "Engineer" and "Engineering Manager"
--    each appear in two departments.
-- check: distinct_values
SELECT DISTINCT country FROM customers ORDER BY country;

-- check: distinct_rows
SELECT (SELECT COUNT(*) FROM employees)                                         AS employee_rows,
       (SELECT COUNT(*) FROM (SELECT DISTINCT job_title FROM employees) t)          AS distinct_titles,
       (SELECT COUNT(*) FROM (SELECT DISTINCT dept_id, job_title FROM employees) t) AS distinct_dept_titles;

-- 7. The first N rows. Always with ORDER BY, or "first" means "whatever came back first".
--    MySQL uses LIMIT (no FETCH FIRST).
-- check: top_3_salaries
SELECT emp_id, first_name, salary
FROM employees
ORDER BY salary DESC, emp_id
LIMIT 3;

-- A page of rows: skip 3, take the next 3 (LIMIT 3, 3 is the older spelling: offset first!).
-- Large offsets are slow (the skipped rows are still read); the README shows keyset paging.
-- check: second_page
SELECT emp_id, first_name, salary
FROM employees
ORDER BY salary DESC, emp_id
LIMIT 3 OFFSET 3;

-- "Top 5 with ties" keeps every row tied with the 5th: 6 people, because Meera and Tom
-- share 150000. MySQL has no WITH TIES, so rank the rows and keep rank <= 5.
-- check: top_5_with_ties unordered
SELECT first_name, salary
FROM (SELECT first_name, salary, RANK() OVER (ORDER BY salary DESC) AS salary_rank
      FROM employees) ranked
WHERE salary_rank <= 5;

-- 8. CASE. The simple form compares one expression with values; the searched form tests
--    conditions in order and stops at the first true one (so order the bands carefully).
--    Without ELSE, a CASE that matches nothing returns NULL.
-- check: case_expressions
SELECT emp_id,
       first_name,
       CASE dept_id WHEN 6 THEN 'Platform' WHEN 7 THEN 'Data' ELSE 'Other' END AS team,
       CASE WHEN salary >= 150000 THEN 'high'
            WHEN salary >= 100000 THEN 'medium'
            ELSE 'standard' END AS band,
       CASE WHEN dept_id IS NULL THEN 'no department' END AS warning
FROM employees
WHERE emp_id IN (1, 5, 9, 11, 20)
ORDER BY emp_id;

-- 9. COALESCE returns its first non-NULL argument; NULLIF(a, b) returns NULL when a = b.
--    NULLIF is the standard guard against dividing by zero.
CREATE TABLE campaign_stats (campaign VARCHAR(20) PRIMARY KEY, clicks INTEGER, orders INTEGER);
INSERT INTO campaign_stats (campaign, clicks, orders) VALUES ('spring', 200, 10), ('summer', 0, 0), ('autumn', NULL, 3);

-- check: coalesce_nullif
SELECT campaign,
       COALESCE(clicks, 0)                                             AS clicks_or_zero,
       COALESCE(clicks, orders, -1)                                    AS first_known,
       ROUND(100.0 * orders / NULLIF(clicks, 0), 2)                    AS conversion_pct
FROM campaign_stats
ORDER BY campaign;

-- 10. String functions. In MySQL || means OR (unless sql_mode has PIPES_AS_CONCAT), so
--     concatenate with CONCAT(), which returns NULL if any argument is NULL (CONCAT_WS skips
--     NULLs). SUBSTRING_INDEX(email, '@', -1) is everything after the last '@'.
--     Remember: LENGTH() counts bytes, CHAR_LENGTH() characters.
-- check: string_functions
SELECT emp_id,
       CONCAT(first_name, ' ', last_name)                           AS full_name,
       UPPER(last_name)                                             AS upper_last,
       CONCAT(LEFT(first_name, 1), LEFT(last_name, 1))              AS initials,
       SUBSTRING_INDEX(email, '@', -1)                              AS email_domain,
       CHAR_LENGTH(first_name)                                      AS name_length,
       REPLACE(job_title, 'Engineer', 'Eng.')                       AS short_title,
       TRIM('  padded  ')                                           AS trimmed
FROM employees
WHERE emp_id IN (1, 7, 12)
ORDER BY emp_id;

-- 11. Date functions: parts of a date, the first day of its month, date + days, the number
--     of days between two dates, and formatting as text (DATE_FORMAT uses % codes).
-- check: date_functions
SELECT order_id,
       order_date,
       YEAR(order_date)                                  AS order_year,
       MONTH(order_date)                                 AS order_month,
       order_date - INTERVAL (DAY(order_date) - 1) DAY   AS month_start,
       order_date + INTERVAL 30 DAY                      AS due_date,
       DATEDIFF(DATE '2025-03-01', order_date)           AS days_before_march_2025,
       DATE_FORMAT(order_date, '%Y-%m')                  AS yyyy_mm
FROM orders
WHERE order_id IN (1, 4, 20)
ORDER BY order_id;
