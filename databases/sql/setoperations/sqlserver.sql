-- Set operations: UNION, UNION ALL, INTERSECT, EXCEPT and their ALL forms (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/setoperations DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- A set operation stacks the results of two queries vertically (a join puts columns side
-- by side). UNION = in either, INTERSECT = in both, EXCEPT = in the first but not the
-- second. SQL Server has UNION ALL but not INTERSECT ALL or EXCEPT ALL (see pattern
-- 6 for the workaround). Without ALL they work on SETS (duplicates removed); with ALL on multisets
-- (duplicates counted). Running example: the cities our customers are in, against the
-- locations of our offices (departments.location, where London appears four times).

-- 1. UNION removes duplicates, UNION ALL keeps every row. UNION even removes duplicates
--    that come from ONE side only: the third count unions the office list with an empty
--    query and still gets 4 distinct cities, not 8 rows. UNION ALL needs no sort or hash
--    to find duplicates, so prefer it whenever duplicates are impossible or wanted.
-- check: union_counts
SELECT (SELECT COUNT(*) FROM (SELECT city FROM customers UNION     SELECT location FROM departments) u) AS union_rows,
       (SELECT COUNT(*) FROM (SELECT city FROM customers UNION ALL SELECT location FROM departments) u) AS union_all_rows,
       (SELECT COUNT(*) FROM (SELECT location FROM departments UNION SELECT city FROM customers WHERE 1 = 0) u) AS offices_deduplicated;

-- 2. One ORDER BY at the very end sorts the WHOLE result. The column names come from the
--    first query (city), and they are what ORDER BY may refer to. A literal column tells
--    the rows apart, and turns duplicates across the two sides into distinct rows.
-- check: union_all_labelled
SELECT 'customer' AS source, city FROM customers WHERE country = 'India'
UNION ALL
SELECT 'office', location FROM departments WHERE location <> 'London'
ORDER BY city, source;

-- 3. INTERSECT: cities that have both a customer and an office.
-- check: intersect_cities
SELECT city FROM customers
INTERSECT
SELECT location FROM departments
ORDER BY city;

-- 4. EXCEPT: cities with customers but no office (Oracle before 21c only knew MINUS).
-- check: except_cities
SELECT city FROM customers
EXCEPT
SELECT location FROM departments
ORDER BY city;

-- 5. EXCEPT on keys is the "anti-join" for whole rows: products that were never ordered.
--    NOT EXISTS does the same and can return the other columns too.
-- check: never_ordered
SELECT product_id FROM products
EXCEPT
SELECT product_id FROM order_items
ORDER BY product_id;

-- 6. The ALL forms keep multiplicity. The office list has London 4 times, Bengaluru 2,
--    Mumbai 1, Pune 1; the customer list has each of those once.
--    INTERSECT ALL keeps min(count left, count right) copies of each value;
--    EXCEPT ALL keeps count left - count right copies (never below zero).
--    SQL Server rejects both ("The 'ALL' version of the INTERSECT operator is not
--    supported"). The GO lines keep it in a batch of its own: SQL Server compiles a whole
--    batch before running it, so one syntax error stops every statement of the batch.
GO
-- expect-error
SELECT location FROM departments
INTERSECT ALL
SELECT city FROM customers;
GO

--    Workaround: number the copies of each value on both sides. ('London', 1) to
--    ('London', 4) on the left meet only ('London', 1) on the right, so plain INTERSECT /
--    EXCEPT on (value, copy number) behaves exactly like the ALL form.
-- check: intersect_all
WITH l AS (SELECT location AS city, ROW_NUMBER() OVER (PARTITION BY location ORDER BY location) AS copy_no FROM departments),
     r AS (SELECT city,             ROW_NUMBER() OVER (PARTITION BY city ORDER BY city)         AS copy_no FROM customers)
SELECT city AS location
FROM (SELECT city, copy_no FROM l
      INTERSECT
      SELECT city, copy_no FROM r) x
ORDER BY location;

-- check: except_all
WITH l AS (SELECT location AS city, ROW_NUMBER() OVER (PARTITION BY location ORDER BY location) AS copy_no FROM departments),
     r AS (SELECT city,             ROW_NUMBER() OVER (PARTITION BY city ORDER BY city)         AS copy_no FROM customers)
SELECT city AS location
FROM (SELECT city, copy_no FROM l
      EXCEPT
      SELECT city, copy_no FROM r) x
ORDER BY location;

-- 7. Precedence: in standard SQL (PostgreSQL, MySQL, SQL Server) INTERSECT binds tighter
--    than UNION and EXCEPT, so this is UK cities UNION (Indian cities INTERSECT offices).
--    Oracle evaluates set operators strictly left to right and returns a different answer
--    (see expected.oracle.json). Parentheses make the intent explicit everywhere.
-- check: precedence_unparenthesised
SELECT city FROM customers WHERE country = 'UK'
UNION
SELECT city FROM customers WHERE country = 'India'
INTERSECT
SELECT location FROM departments
ORDER BY city;

-- check: precedence_parenthesised
SELECT city FROM customers WHERE country = 'UK'
UNION
(SELECT city FROM customers WHERE country = 'India'
 INTERSECT
 SELECT location FROM departments)
ORDER BY city;

-- 8. NULLs compare as EQUAL in set operations (they are "not distinct"), although
--    NULL = NULL is not true in a WHERE or a join. INTERSECT finds the shared NULL, the
--    equality join does not, and UNION keeps a single NULL.
CREATE TABLE codes_a (code VARCHAR(5));
CREATE TABLE codes_b (code VARCHAR(5));
INSERT INTO codes_a VALUES ('x'), (NULL);
INSERT INTO codes_b VALUES (NULL), ('y');

-- check: nulls_in_intersect
SELECT code FROM codes_a
INTERSECT
SELECT code FROM codes_b;

-- check: nulls_in_join
SELECT COUNT(*) AS matches
FROM codes_a a
JOIN codes_b b ON a.code = b.code;

-- NULLs sort first in some databases and last in others, so a CASE pins them last.
-- The ORDER BY of a compound query may only name result columns, not expressions
-- (PostgreSQL, Oracle and SQL Server refuse the CASE there), so the UNION goes in a subquery.
-- check: nulls_in_union
SELECT code
FROM (SELECT code FROM codes_a
      UNION
      SELECT code FROM codes_b) u
ORDER BY CASE WHEN code IS NULL THEN 1 ELSE 0 END, code;

GO
-- 9. The rules: both queries must return the same NUMBER of columns, and each column pair
--    must have compatible types. A different column count fails in every database.
-- expect-error
SELECT city, country FROM customers
UNION
SELECT location FROM departments;
GO

-- A text column against an integer column fails in PostgreSQL, Oracle and SQL Server
-- (MySQL silently converts both to text instead).
-- expect-error
SELECT customer_id FROM customers
UNION
SELECT city FROM customers;
GO

-- The fix is an explicit CAST, so the result type is your choice, not the optimiser's.
-- check: explicit_cast
SELECT CAST(customer_id AS VARCHAR(20)) AS label FROM customers WHERE customer_id <= 2
UNION ALL
SELECT city FROM customers WHERE customer_id <= 2
ORDER BY label;
GO

-- 10. ORDER BY belongs to the whole compound query, never to one branch. An ORDER BY in
--     the middle is a syntax error everywhere. (To sort or limit one branch, put it in
--     a derived table with its own TOP (n) ... ORDER BY.)
-- expect-error
SELECT city FROM customers ORDER BY city
UNION
SELECT location FROM departments;
