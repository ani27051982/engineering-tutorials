-- Subqueries: scalar, correlated, IN, EXISTS, ANY/ALL, derived tables, LATERAL (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/subqueries DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--          Each statement marked expect-error sits in its own GO batch, because some
--          errors (conversions, compile errors) abort the rest of a batch.
--
-- A subquery is a SELECT inside another statement. What it may return depends on where it
-- sits: one value (scalar: in SELECT, WHERE or HAVING), a list of values (after IN, ANY,
-- ALL), a yes/no (EXISTS), or a whole table (in FROM: a derived table). A correlated
-- subquery refers to the outer row and is logically re-evaluated for every outer row.

-- 1. Scalar subquery in WHERE: employees paid more than the company average (122000).
-- check: above_company_average
SELECT emp_id, first_name, salary
FROM employees
WHERE salary > (SELECT AVG(salary) FROM employees)
ORDER BY salary DESC, emp_id;

-- 2. Scalar subquery in SELECT: each person's gap to the top salary.
-- check: scalar_in_select
SELECT emp_id,
       first_name,
       salary,
       (SELECT MAX(salary) FROM employees) - salary AS below_top
FROM employees
WHERE dept_id = 7
ORDER BY emp_id;

GO
-- A scalar subquery must return at most ONE row; zero rows gives NULL, two rows is an error.
-- expect-error
SELECT first_name, (SELECT emp_id FROM employees m WHERE m.dept_id = 6) AS colleague
FROM employees
WHERE emp_id = 1;
GO

-- 3. Correlated subquery: earns more than the average of THEIR OWN department. The inner
--    query uses e.dept_id from the outer row.
-- check: correlated_above_dept_average
SELECT e.emp_id, e.first_name, e.dept_id, e.salary
FROM employees e
WHERE e.salary > (SELECT AVG(i.salary) FROM employees i WHERE i.dept_id = e.dept_id)
ORDER BY e.dept_id, e.emp_id;

-- The same question as a join to a derived table that computes every department's
-- average once. Same rows; often a better plan on big tables (most optimizers do this
-- rewrite themselves for simple cases).
-- check: correlated_as_join
SELECT e.emp_id, e.first_name, e.dept_id, e.salary
FROM employees e
JOIN (SELECT dept_id, AVG(salary) AS avg_salary
      FROM employees
      GROUP BY dept_id) d ON d.dept_id = e.dept_id
WHERE e.salary > d.avg_salary
ORDER BY e.dept_id, e.emp_id;

-- 4. IN (subquery): products that were sold in 2025.
-- check: in_subquery
SELECT product_id, product_name
FROM products
WHERE product_id IN (SELECT oi.product_id
                     FROM order_items oi
                     JOIN orders o ON o.order_id = oi.order_id
                     WHERE o.order_date >= '2025-01-01')
ORDER BY product_id;

-- 5. EXISTS: customers with at least one cancelled order. The SELECT list inside EXISTS
--    is ignored; SELECT 1 is the convention.
-- check: exists_subquery
SELECT c.customer_id, c.customer_name
FROM customers c
WHERE EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.customer_id AND o.status = 'cancelled')
ORDER BY c.customer_id;

-- 6. ALL and ANY compare with every value of a list. Department 7 earns 95000 to 150000.
--    > ALL: more than every one of them (more than the max).
-- check: greater_than_all
SELECT emp_id, first_name, salary
FROM employees
WHERE salary > ALL (SELECT salary FROM employees WHERE dept_id = 7)
ORDER BY emp_id;

--    > ANY (also spelled SOME): more than at least one of them (more than the min).
-- check: greater_than_any
SELECT COUNT(*) AS earn_more_than_someone_in_data
FROM employees
WHERE salary > ANY (SELECT salary FROM employees WHERE dept_id = 7);

-- ALL over an EMPTY list is TRUE for every row (nothing to be smaller than): Legal has no
-- employees, so all 20 employees "earn more than everyone in Legal".
-- check: all_over_empty_list
SELECT COUNT(*) AS employees
FROM employees
WHERE salary > ALL (SELECT salary FROM employees WHERE dept_id = 8);

-- 7. Derived table (subquery in FROM): aggregate first, then filter and join the result
--    like any table. SQL Server requires the alias, and a derived table may not have an
--    ORDER BY (unless it also has TOP or OFFSET).
-- check: derived_table
SELECT d.dept_name, t.headcount, t.avg_salary
FROM (SELECT dept_id, COUNT(*) AS headcount, ROUND(AVG(salary), 2) AS avg_salary
      FROM employees
      GROUP BY dept_id) t
JOIN departments d ON d.dept_id = t.dept_id
WHERE t.headcount >= 3
ORDER BY t.avg_salary DESC;

-- 8. Subquery in HAVING: departments whose average is above the company average.
-- check: subquery_in_having
SELECT dept_id, ROUND(AVG(salary), 2) AS avg_salary
FROM employees
WHERE dept_id IS NOT NULL
GROUP BY dept_id
HAVING AVG(salary) > (SELECT AVG(salary) FROM employees)
ORDER BY dept_id;

-- 9. The NOT IN trap again, with a self-reference: "employees who manage nobody". The
--    list of manager_ids contains NULL (the CEO has no manager), so NOT IN returns NOTHING.
-- check: not_in_null_trap
SELECT emp_id, first_name
FROM employees
WHERE emp_id NOT IN (SELECT manager_id FROM employees)
ORDER BY emp_id;

-- NOT EXISTS asks the right question and is not fooled by the NULL: 12 people.
-- check: not_exists_fix
SELECT e.emp_id, e.first_name
FROM employees e
WHERE NOT EXISTS (SELECT 1 FROM employees r WHERE r.manager_id = e.emp_id)
ORDER BY e.emp_id;

-- 10. CROSS APPLY: a table expression in FROM that may use columns of the tables before it,
--     so it can return several columns and rows per outer row (the standard calls this
--     LATERAL). Each customer's latest order: a "top 1 per group" without window functions.
--     OUTER APPLY would keep customers without orders, like a LEFT JOIN.
-- check: lateral_latest_order
SELECT c.customer_id, c.customer_name, latest.order_id, latest.order_date
FROM customers c
CROSS APPLY (SELECT TOP (1) o.order_id, o.order_date
             FROM orders o
             WHERE o.customer_id = c.customer_id
             ORDER BY o.order_date DESC, o.order_id DESC) latest
WHERE c.country = 'India'
ORDER BY c.customer_id;

-- 11. A correlated subquery in UPDATE: store each department's headcount. SQL Server does
--     not take an alias right after UPDATE, so the subquery names the table itself
--     (UPDATE s SET ... FROM dept_summary s is the alias form).
CREATE TABLE dept_summary (dept_id INT PRIMARY KEY, headcount INT);
INSERT INTO dept_summary (dept_id, headcount) SELECT dept_id, 0 FROM departments;
UPDATE dept_summary
SET headcount = (SELECT COUNT(*) FROM employees e WHERE e.dept_id = dept_summary.dept_id);

-- check: correlated_update
SELECT dept_id, headcount FROM dept_summary ORDER BY dept_id;
