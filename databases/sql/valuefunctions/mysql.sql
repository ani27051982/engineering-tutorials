-- Value window functions: LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/valuefunctions DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- A value function returns a value taken from ANOTHER row of the window: the row before
-- (LAG), the row after (LEAD), or the first / last / nth row of the window frame. The
-- ranking functions (see ../ranking) number rows; these ones look sideways at neighbours.
-- MySQL 8.4 has all five. It parses IGNORE NULLS and FROM LAST but rejects both with
-- "This version of MySQL doesn't yet support ...", so this script shows the workarounds.

-- 1. Day-over-day change. LAG(amount) is the amount of the PREVIOUS ROW in sale_date
--    order. Gotcha: "previous row" is not "previous calendar day". North has no sales on
--    4, 5 and 9 January, so on the 6th LAG reaches back to the 3rd. prev_date shows it.
--    (Do not call a column "change": CHANGE is a reserved word in MySQL.)
-- check: day_over_day
SELECT sale_date,
       amount,
       LAG(sale_date) OVER (ORDER BY sale_date) AS prev_date,
       LAG(amount)    OVER (ORDER BY sale_date) AS prev_amount,
       amount - LAG(amount) OVER (ORDER BY sale_date) AS amount_change,
       ROUND(100 * (amount - LAG(amount) OVER (ORDER BY sale_date))
                 / LAG(amount) OVER (ORDER BY sale_date), 1) AS pct_change
FROM daily_sales
WHERE region = 'North'
ORDER BY sale_date;

-- 2. The optional arguments: LAG(expr, offset, default). offset = how many rows back
--    (LEAD: forward), default = what to return when that row does not exist (instead of
--    NULL). PARTITION BY region keeps South's rows from leaking into North's.
--    Gotcha: WHERE runs before window functions, so the last row's LEAD is the default
--    even though the table has later days: the window only sees rows that passed WHERE.
-- check: offset_and_default
SELECT region,
       sale_date,
       amount,
       LAG(amount, 1, 0)  OVER (PARTITION BY region ORDER BY sale_date) AS prev_or_zero,
       LAG(amount, 2)     OVER (PARTITION BY region ORDER BY sale_date) AS two_back,
       LEAD(amount, 1, 0) OVER (PARTITION BY region ORDER BY sale_date) AS next_or_zero
FROM daily_sales
WHERE sale_date <= DATE '2025-01-03'
ORDER BY region, sale_date;

-- 3. Previous and next order of the same customer: the classic "time between purchases".
--    order_id breaks ties when a customer orders twice on one day. In MySQL date - date
--    is NOT a day count (it subtracts the dates as numbers like 20240202 - 20240115),
--    so use DATEDIFF(later, earlier).
-- check: previous_order_per_customer
SELECT customer_id,
       order_id,
       order_date,
       LAG(order_date)  OVER (PARTITION BY customer_id ORDER BY order_date, order_id) AS prev_order_date,
       DATEDIFF(order_date, LAG(order_date) OVER (PARTITION BY customer_id ORDER BY order_date, order_id)) AS days_since_prev,
       LEAD(order_id)   OVER (PARTITION BY customer_id ORDER BY order_date, order_id) AS next_order_id
FROM orders
WHERE customer_id IN (1, 2)
ORDER BY customer_id, order_date, order_id;

-- 4. FIRST_VALUE / LAST_VALUE and the default-frame trap. With ORDER BY and no frame
--    clause, the frame is RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW: it ENDS at
--    the current row, so LAST_VALUE just returns the current row's amount. FIRST_VALUE
--    looks fine only because the frame always starts at the first row.
--    Fix: ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING (the whole partition).
-- check: last_value_trap
SELECT sale_date,
       amount,
       FIRST_VALUE(amount) OVER (ORDER BY sale_date) AS first_amount,
       LAST_VALUE(amount)  OVER (ORDER BY sale_date) AS last_default_frame,
       LAST_VALUE(amount)  OVER (ORDER BY sale_date
                                 ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS last_full_frame,
       amount - FIRST_VALUE(amount) OVER (ORDER BY sale_date) AS growth_since_first
FROM daily_sales
WHERE region = 'North' AND sale_date <= DATE '2025-01-07'
ORDER BY sale_date;

-- 5. NTH_VALUE(expr, n): the nth row of the frame. Same trap: with the default frame the
--    first row's frame holds one row, so "the 2nd value" does not exist yet (NULL).
--    A named WINDOW clause avoids repeating the frame.
-- check: nth_value_frame
SELECT sale_date,
       amount,
       NTH_VALUE(amount, 2) OVER (ORDER BY sale_date) AS second_default_frame,
       NTH_VALUE(amount, 2) OVER whole_month          AS second_full_frame
FROM daily_sales
WHERE region = 'North' AND sale_date <= DATE '2025-01-06'
WINDOW whole_month AS (ORDER BY sale_date ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)
ORDER BY sale_date;

-- 6. Second-to-last value per region. Oracle can count from the end (NTH_VALUE ... FROM
--    LAST); MySQL only accepts FROM FIRST, so reverse the ORDER BY and count from the start.
--    DISTINCT collapses the identical per-row values into one row per region.
-- check: second_to_last
SELECT DISTINCT region,
       NTH_VALUE(sale_date, 2) OVER (PARTITION BY region ORDER BY sale_date DESC
                                     ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS second_last_day,
       NTH_VALUE(amount, 2)    OVER (PARTITION BY region ORDER BY sale_date DESC
                                     ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS second_last_amount
FROM daily_sales
ORDER BY region;

-- 7. The ROW_NUMBER way to get the nth row (the only way in SQL Server, and portable):
--    number the rows in a CTE, then pick rn = 2 with a conditional aggregate.
-- check: nth_with_row_number
WITH numbered AS (
    SELECT region, sale_date, amount,
           ROW_NUMBER() OVER (PARTITION BY region ORDER BY sale_date) AS rn
    FROM daily_sales
)
SELECT region,
       MAX(CASE WHEN rn = 2 THEN sale_date END) AS second_day,
       MAX(CASE WHEN rn = 2 THEN amount END)    AS second_amount,
       MAX(CASE WHEN rn = 3 THEN amount END)    AS third_amount
FROM numbered
GROUP BY region
ORDER BY region;

-- 8. IGNORE NULLS: "carry the last known reading forward". A sensor misses some days.
--    Oracle and SQL Server 2022 write LAST_VALUE(x) IGNORE NULLS; MySQL rejects it, so
--    use the counting trick: COUNT(x) only counts non-NULL values, so it stays the same
--    on every NULL row and puts each gap in the group of the last known reading; MAX over
--    that group is the reading.
CREATE TABLE sensor_readings (
    reading_day INTEGER PRIMARY KEY,
    temperature INTEGER
);
INSERT INTO sensor_readings VALUES (1, 21), (2, NULL), (3, NULL), (4, 24), (5, NULL), (6, 19), (7, NULL);

-- check: fill_forward
WITH grouped AS (
    SELECT reading_day,
           temperature,
           COUNT(temperature) OVER (ORDER BY reading_day) AS grp
    FROM sensor_readings
)
SELECT reading_day,
       temperature,
       MAX(temperature) OVER (PARTITION BY grp) AS last_known
FROM grouped
ORDER BY reading_day;

-- 9. The previous NON-NULL reading (LAG ... IGNORE NULLS elsewhere). Here: the last known
--    value of the previous row's group, i.e. last_known shifted down by one row.
-- check: previous_known
WITH grouped AS (
    SELECT reading_day,
           temperature,
           COUNT(temperature) OVER (ORDER BY reading_day) AS grp
    FROM sensor_readings
), filled AS (
    SELECT reading_day, temperature, MAX(temperature) OVER (PARTITION BY grp) AS last_known
    FROM grouped
)
SELECT reading_day,
       temperature,
       LAG(last_known) OVER (ORDER BY reading_day) AS prev_known
FROM filled
ORDER BY reading_day;
