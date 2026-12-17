-- Ranking window functions (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/ranking DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- A ranking function numbers the rows of each window (PARTITION BY) in the window's
-- ORDER BY. They differ only in how they treat ties, which is why the sample data has
-- two pairs of employees on the same salary (Meera/Tom at 150000, Priya/Arjun at 120000).

-- 1. The four ways to number tied rows, over the whole company.
--    ROW_NUMBER: always 1,2,3...; ties get an arbitrary order unless you add a tie-breaker.
--    RANK:       ties share a number and the next number is skipped (1,2,2,4).
--    DENSE_RANK: ties share a number and nothing is skipped (1,2,2,3).
-- check: tie_handling
SELECT first_name,
       salary,
       ROW_NUMBER() OVER (ORDER BY salary DESC, emp_id) AS row_num,
       RANK()       OVER (ORDER BY salary DESC)         AS rnk,
       DENSE_RANK() OVER (ORDER BY salary DESC)         AS dense_rnk
FROM employees
WHERE salary >= 115000
ORDER BY salary DESC, emp_id;

-- 2. PARTITION BY restarts the numbering in every department.
-- check: rank_within_department
SELECT dept_id,
       first_name,
       salary,
       RANK() OVER (PARTITION BY dept_id ORDER BY salary DESC) AS rank_in_dept
FROM employees
WHERE dept_id IN (6, 7)
ORDER BY dept_id, rank_in_dept, emp_id;

-- 3. NTILE(n) deals the ordered rows into n buckets as evenly as it can; the first
--    buckets get the extra rows (20 rows into 3 buckets = 7, 7, 6).
-- check: salary_thirds
SELECT bucket, COUNT(*) AS employees, MIN(salary) AS lowest, MAX(salary) AS highest
FROM (SELECT salary, NTILE(3) OVER (ORDER BY salary DESC, emp_id) AS bucket FROM employees) q  -- no AS before a table alias in Oracle
GROUP BY bucket
ORDER BY bucket;

-- 4. PERCENT_RANK = (rank - 1) / (rows - 1): 0 for the first row, 1 for the last.
--    CUME_DIST    = rows at or before this one (ties included) / rows: never 0.
-- check: relative_rank
SELECT first_name,
       salary,
       ROUND(PERCENT_RANK() OVER (ORDER BY salary), 2) AS pct_rank,
       ROUND(CUME_DIST()    OVER (ORDER BY salary), 2) AS cume_share
FROM employees
WHERE dept_id = 6
ORDER BY salary, emp_id;
