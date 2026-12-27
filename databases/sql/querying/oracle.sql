-- Querying a table: SELECT, WHERE, ORDER BY, DISTINCT, LIMIT, CASE, COALESCE (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/querying DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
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
CREATE TABLE promo_codes (code VARCHAR2(20) PRIMARY KEY, note VARCHAR2(40));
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

-- LIKE is case-sensitive in Oracle (NLS_COMP=BINARY) and PostgreSQL, so no row starts with
-- lower-case 'a'; MySQL and SQL Server's default collations are case-insensitive and
-- return 3 rows. Oracle can switch per session with NLS_COMP=LINGUISTIC, NLS_SORT=BINARY_CI.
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
       (SELECT COUNT(*) FROM employees WHERE manager_id IS NULL) AS is_null
FROM dual;

-- The trap in practice: "not in department 6" silently drops Hugo, whose dept_id is NULL
-- (NULL <> 6 is UNKNOWN). 20 employees, 5 in dept 6, but only 14 rows come back.
-- check: not_equal_drops_nulls
SELECT COUNT(*)                                              AS all_employees,
       SUM(CASE WHEN dept_id = 6 THEN 1 ELSE 0 END)          AS in_dept_6,
       SUM(CASE WHEN dept_id <> 6 THEN 1 ELSE 0 END)         AS not_6_naive,
       SUM(CASE WHEN dept_id <> 6 OR dept_id IS NULL THEN 1 ELSE 0 END) AS not_6_with_nulls
FROM employees;

-- 5. ORDER BY and NULLs: Oracle and PostgreSQL sort NULL as the LARGEST value (last when
--    ascending, first when descending); MySQL and SQL Server put it first. Hugo has no dept.
-- check: nulls_default_order
SELECT emp_id, first_name, dept_id
FROM employees
WHERE salary < 80000
ORDER BY dept_id;

-- NULLS FIRST / NULLS LAST say it explicitly (PostgreSQL and Oracle only).
-- check: nulls_first_explicit
SELECT emp_id, first_name, dept_id
FROM employees
WHERE salary < 80000
ORDER BY dept_id NULLS FIRST;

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
       (SELECT COUNT(*) FROM (SELECT DISTINCT dept_id, job_title FROM employees) t) AS distinct_dept_titles
FROM dual;

-- 7. The first N rows. Always with ORDER BY, or "first" means "whatever came back first".
--    FETCH FIRST is Oracle 12c+; before that: WHERE ROWNUM <= 3 around an ordered subquery
--    (ROWNUM is assigned BEFORE ORDER BY, so ROWNUM in the same query takes 3 random rows).
-- check: top_3_salaries
SELECT emp_id, first_name, salary
FROM employees
ORDER BY salary DESC, emp_id
FETCH FIRST 3 ROWS ONLY;

-- A page of rows: skip 3, take the next 3.
-- Large offsets are slow (the skipped rows are still read); the README shows keyset paging.
-- check: second_page
SELECT emp_id, first_name, salary
FROM employees
ORDER BY salary DESC, emp_id
OFFSET 3 ROWS FETCH NEXT 3 ROWS ONLY;

-- WITH TIES keeps every row tied with the last one: the top 5 salaries are 6 people
-- because Meera and Tom share 150000.
-- check: top_5_with_ties unordered
SELECT first_name, salary
FROM employees
ORDER BY salary DESC
FETCH FIRST 5 ROWS WITH TIES;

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
CREATE TABLE campaign_stats (campaign VARCHAR2(20) PRIMARY KEY, clicks NUMBER(10), orders NUMBER(10));
INSERT INTO campaign_stats (campaign, clicks, orders) VALUES ('spring', 200, 10), ('summer', 0, 0), ('autumn', NULL, 3);

-- check: coalesce_nullif
SELECT campaign,
       COALESCE(clicks, 0)                                             AS clicks_or_zero,
       COALESCE(clicks, orders, -1)                                    AS first_known,
       ROUND(100.0 * orders / NULLIF(clicks, 0), 2)                    AS conversion_pct
FROM campaign_stats
ORDER BY campaign;

-- 10. String functions. || concatenates; because NULL and '' are the same in Oracle,
--     'a' || NULL is 'a' (PostgreSQL gives NULL). Oracle has no LEFT(): use SUBSTR(s, 1, n).
--     INSTR finds the '@', SUBSTR takes the rest.
-- check: string_functions
SELECT emp_id,
       first_name || ' ' || last_name                               AS full_name,
       UPPER(last_name)                                             AS upper_last,
       SUBSTR(first_name, 1, 1) || SUBSTR(last_name, 1, 1)          AS initials,
       SUBSTR(email, INSTR(email, '@') + 1)                         AS email_domain,
       LENGTH(first_name)                                           AS name_length,
       REPLACE(job_title, 'Engineer', 'Eng.')                       AS short_title,
       TRIM('  padded  ')                                           AS trimmed
FROM employees
WHERE emp_id IN (1, 7, 12)
ORDER BY emp_id;

-- 11. Date functions: parts of a date, the first day of its month, date + days, the number
--     of days between two dates, and formatting as text. TRUNC(date, 'MM') is the month start.
-- check: date_functions
SELECT order_id,
       order_date,
       EXTRACT(YEAR FROM order_date)                     AS order_year,
       EXTRACT(MONTH FROM order_date)                    AS order_month,
       TRUNC(order_date, 'MM')                           AS month_start,
       order_date + 30                                   AS due_date,
       DATE '2025-03-01' - order_date                    AS days_before_march_2025,
       TO_CHAR(order_date, 'YYYY-MM')                    AS yyyy_mm
FROM orders
WHERE order_id IN (1, 4, 20)
ORDER BY order_id;
