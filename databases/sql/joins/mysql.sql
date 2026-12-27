-- Joins: inner, outer, cross, self, semi and anti joins (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/joins DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- A join combines rows of two tables that satisfy the ON condition. The kinds differ in
-- what happens to rows WITHOUT a partner: inner drops them, outer joins keep them with
-- NULLs, semi and anti joins only ask "does a partner exist?". The sample data has rows
-- without partners on purpose: Hugo (employee 20) has no department, the Legal department
-- (8) has no employees, Juniper Health (customer 10) never ordered, the Webcam (product 10)
-- was never sold.

-- 1. INNER JOIN keeps only pairs that match. Hugo (no dept) and Legal (no staff) vanish.
-- check: inner_join
SELECT e.emp_id, e.first_name, d.dept_name
FROM employees e
INNER JOIN departments d ON d.dept_id = e.dept_id
WHERE d.dept_id IN (3, 4)
ORDER BY e.emp_id;

-- check: inner_join_counts
SELECT (SELECT COUNT(*) FROM employees) AS employees,
       (SELECT COUNT(*) FROM employees e JOIN departments d ON d.dept_id = e.dept_id) AS matched_rows;

-- 2. LEFT JOIN keeps every row of the LEFT table; the right side is NULL where nothing matched.
--    Legal appears once, with no employee.
-- check: left_join
SELECT d.dept_id, d.dept_name, e.first_name
FROM departments d
LEFT JOIN employees e ON e.dept_id = d.dept_id
WHERE d.dept_id IN (5, 8)
ORDER BY d.dept_id, e.emp_id;

-- 3. RIGHT JOIN is the mirror image: every row of the RIGHT table. Most people rewrite it as
--    a LEFT JOIN with the tables swapped, which reads more easily; the result is the same.
-- check: right_join
SELECT d.dept_id, d.dept_name, e.first_name
FROM employees e
RIGHT JOIN departments d ON e.dept_id = d.dept_id
WHERE d.dept_id IN (5, 8)
ORDER BY d.dept_id, e.emp_id;

-- 4. FULL OUTER JOIN keeps unmatched rows from BOTH sides. MySQL has no FULL JOIN (and
--    "FROM a FULL JOIN b" without an alias parses FULL as a's alias: a silent inner join),
--    so build it from a LEFT JOIN plus the right-only
--    rows of a RIGHT JOIN. UNION ALL with "left side IS NULL" in the second half is exact;
--    the common "LEFT JOIN UNION RIGHT JOIN" also works but UNION's duplicate removal
--    would wrongly merge rows that are genuinely identical.
--    Here only the unmatched rows are listed: Hugo without a department and Legal without employees.
-- check: full_outer_join
SELECT first_name, dept_name
FROM (SELECT e.first_name, d.dept_name, e.emp_id AS sort_key
      FROM employees e
      LEFT JOIN departments d ON d.dept_id = e.dept_id
      WHERE d.dept_id IS NULL
      UNION ALL
      SELECT e.first_name, d.dept_name, 1000 + d.dept_id
      FROM employees e
      RIGHT JOIN departments d ON d.dept_id = e.dept_id
      WHERE e.emp_id IS NULL) unmatched
ORDER BY sort_key;

-- 20 employees matched or not, plus Legal = 21 rows.
-- check: full_outer_join_count
SELECT COUNT(*) AS full_rows
FROM (SELECT e.emp_id
      FROM employees e
      LEFT JOIN departments d ON d.dept_id = e.dept_id
      UNION ALL
      SELECT e.emp_id
      FROM employees e
      RIGHT JOIN departments d ON d.dept_id = e.dept_id
      WHERE e.emp_id IS NULL) full_join;

-- 5. CROSS JOIN pairs every row with every row (rows = rows_a * rows_b). Useful to build
--    a grid, e.g. every region with every product category, before filling in figures.
-- check: cross_join
SELECT r.region, c.category
FROM (SELECT DISTINCT region FROM daily_sales) r
CROSS JOIN (SELECT DISTINCT category FROM products) c
ORDER BY r.region, c.category;

-- 6. Self join: the same table twice under two aliases. Each employee with their manager.
--    LEFT JOIN, because the CEO has no manager and must not disappear.
-- check: self_join
SELECT e.emp_id, e.first_name AS employee, m.first_name AS manager
FROM employees e
LEFT JOIN employees m ON m.emp_id = e.manager_id
WHERE e.emp_id IN (1, 2, 5, 9, 16)
ORDER BY e.emp_id;

-- 7. Joining several tables: order 7 with its customer, its lines and product names.
-- check: three_table_join
SELECT o.order_id, c.customer_name, p.product_name, oi.quantity, oi.quantity * oi.unit_price AS line_total
FROM orders o
JOIN customers c    ON c.customer_id = o.customer_id
JOIN order_items oi ON oi.order_id = o.order_id
JOIN products p     ON p.product_id = oi.product_id
WHERE o.order_id = 7
ORDER BY p.product_id;

-- 8. Semi join: "customers who ordered in 2025". EXISTS stops at the first matching order
--    and returns each customer once.
-- check: semi_join_exists
SELECT c.customer_id, c.customer_name
FROM customers c
WHERE EXISTS (SELECT 1 FROM orders o
              WHERE o.customer_id = c.customer_id
                AND o.order_date >= DATE '2025-01-01')
ORDER BY c.customer_id;

-- IN with a subquery is the same semi join (and usually the same plan).
-- check: semi_join_in
SELECT c.customer_id, c.customer_name
FROM customers c
WHERE c.customer_id IN (SELECT o.customer_id FROM orders o WHERE o.order_date >= DATE '2025-01-01')
ORDER BY c.customer_id;

-- A plain JOIN is NOT a semi join: a customer with several matching orders comes back
-- several times (Acme has orders 1, 3, 9, 17 and 23: five rows). Do not "fix" that with DISTINCT.
-- check: join_duplicates
SELECT (SELECT COUNT(*) FROM customers c JOIN orders o ON o.customer_id = c.customer_id) AS join_rows,
       (SELECT COUNT(*) FROM customers c WHERE EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.customer_id)) AS exists_rows;

-- 9. Anti join: rows with NO partner. Departments without employees.
--    NOT EXISTS: correct and NULL-safe.
-- check: anti_join_not_exists
SELECT d.dept_id, d.dept_name
FROM departments d
WHERE NOT EXISTS (SELECT 1 FROM employees e WHERE e.dept_id = d.dept_id)
ORDER BY d.dept_id;

-- LEFT JOIN ... WHERE right side IS NULL: the same answer. Test the join column (or a
-- NOT NULL column) of the right table, never a column that may be NULL by itself.
-- check: anti_join_left_join
SELECT d.dept_id, d.dept_name
FROM departments d
LEFT JOIN employees e ON e.dept_id = d.dept_id
WHERE e.emp_id IS NULL
ORDER BY d.dept_id;

-- The NOT IN trap: employees.dept_id contains a NULL (Hugo). "8 NOT IN (1, 2, ..., NULL)"
-- means 8 <> 1 AND ... AND 8 <> NULL, and the last part is UNKNOWN, so NO row qualifies.
-- check: anti_join_not_in_null_trap
SELECT d.dept_id, d.dept_name
FROM departments d
WHERE d.dept_id NOT IN (SELECT e.dept_id FROM employees e)
ORDER BY d.dept_id;

-- NOT IN is only safe when the subquery cannot return NULL.
-- check: anti_join_not_in_fixed
SELECT d.dept_id, d.dept_name
FROM departments d
WHERE d.dept_id NOT IN (SELECT e.dept_id FROM employees e WHERE e.dept_id IS NOT NULL)
ORDER BY d.dept_id;

-- 10. ON versus WHERE in an outer join. A condition on the RIGHT table in ON decides which
--     rows match; departments without a match are still kept (with NULLs).
-- check: filter_in_on
SELECT d.dept_id, d.dept_name, e.first_name
FROM departments d
LEFT JOIN employees e ON e.dept_id = d.dept_id AND e.salary >= 180000
ORDER BY d.dept_id, e.emp_id;

-- The same condition in WHERE runs AFTER the join and throws away the NULL rows, so the
-- LEFT JOIN quietly becomes an INNER JOIN: only 4 departments remain.
-- check: filter_in_where
SELECT d.dept_id, d.dept_name, e.first_name
FROM departments d
LEFT JOIN employees e ON e.dept_id = d.dept_id
WHERE e.salary >= 180000
ORDER BY d.dept_id, e.emp_id;

-- 11. A non-equi join: the ON condition can be any condition, e.g. a salary band table.
--    max_salary is the first value ABOVE the band (>= min AND < max). With BETWEEN 0 AND 79999
--    and BETWEEN 80000 AND 119999, a salary of 79999.50 would be in no band at all.
CREATE TABLE salary_bands (band VARCHAR(10) PRIMARY KEY, min_salary INTEGER, max_salary INTEGER);
INSERT INTO salary_bands (band, min_salary, max_salary) VALUES ('B1', 0, 80000), ('B2', 80000, 120000), ('B3', 120000, 1000000);

-- check: non_equi_join
SELECT b.band, COUNT(e.emp_id) AS employees
FROM salary_bands b
LEFT JOIN employees e ON e.salary >= b.min_salary AND e.salary < b.max_salary
GROUP BY b.band
ORDER BY b.band;

-- A salary between two whole numbers must land in one band as well.
-- check: band_of_fractional_salary
SELECT b.band FROM salary_bands b WHERE 79999.50 >= b.min_salary AND 79999.50 < b.max_salary;
