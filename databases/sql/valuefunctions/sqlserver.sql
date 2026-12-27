-- Value window functions: LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/valuefunctions DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -d db -i ../seed/sqlserver.sql,sqlserver.sql.
--
-- A value function returns a value taken from ANOTHER row of the window: the row before
-- (LAG), the row after (LEAD), or the first / last / nth row of the window frame. The
-- ranking functions (see ../ranking) number rows; these ones look sideways at neighbours.
-- SQL Server has LAG, LEAD, FIRST_VALUE and LAST_VALUE (2012+), IGNORE NULLS and the
-- WINDOW clause (2022+, compatibility level 160), but no NTH_VALUE.
-- T-SQL has no DATE '...' literal: a plain string compared with a DATE column converts.

-- 1. Day-over-day change. LAG(amount) is the amount of the PREVIOUS ROW in sale_date
--    order. Gotcha: "previous row" is not "previous calendar day". North has no sales on
--    4, 5 and 9 January, so on the 6th LAG reaches back to the 3rd. prev_date shows it.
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
WHERE sale_date <= '2025-01-03'
ORDER BY region, sale_date;

-- 3. Previous and next order of the same customer: the classic "time between purchases".
--    order_id breaks ties when a customer orders twice on one day. DATEDIFF(day, start,
--    end) counts day boundaries crossed; note the argument order (start first).
-- check: previous_order_per_customer
SELECT customer_id,
       order_id,
       order_date,
       LAG(order_date)  OVER (PARTITION BY customer_id ORDER BY order_date, order_id) AS prev_order_date,
       DATEDIFF(day, LAG(order_date) OVER (PARTITION BY customer_id ORDER BY order_date, order_id), order_date) AS days_since_prev,
       LEAD(order_id)   OVER (PARTITION BY customer_id ORDER BY order_date, order_id) AS next_order_id
FROM orders
WHERE customer_id IN (1, 2)
ORDER BY customer_id, order_date, order_id;

-- 4. FIRST_VALUE / LAST_VALUE and the default-frame trap. With ORDER BY and no frame
--    clause, the frame is RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW: it ENDS at
--    the current row, so LAST_VALUE just returns the current row's amount. FIRST_VALUE
--    looks fine only because the frame always starts at the first row.
--    Fix: ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING (the whole partition).
--    In SQL Server the RANGE default is also slower: it spools to an on-disk worktable,
--    while a ROWS frame can usually use the faster in-memory spool.
-- check: last_value_trap
SELECT sale_date,
       amount,
       FIRST_VALUE(amount) OVER (ORDER BY sale_date) AS first_amount,
       LAST_VALUE(amount)  OVER (ORDER BY sale_date) AS last_default_frame,
       LAST_VALUE(amount)  OVER (ORDER BY sale_date
                                 ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS last_full_frame,
       amount - FIRST_VALUE(amount) OVER (ORDER BY sale_date) AS growth_since_first
FROM daily_sales
WHERE region = 'North' AND sale_date <= '2025-01-07'
ORDER BY sale_date;

-- 5. No NTH_VALUE in SQL Server. Number the rows first, then a windowed MAX of
--    "amount when rn = 2" plays NTH_VALUE(amount, 2). The frame trap carries over: a
--    running frame (ROWS UNBOUNDED PRECEDING) has not reached row 2 on the first row,
--    the empty OVER () frame is the whole partition. The WINDOW clause is new in 2022.
-- check: nth_value_frame
WITH numbered AS (
    SELECT sale_date, amount, ROW_NUMBER() OVER (ORDER BY sale_date) AS rn
    FROM daily_sales
    WHERE region = 'North' AND sale_date <= '2025-01-06'
)
SELECT sale_date,
       amount,
       MAX(CASE WHEN rn = 2 THEN amount END) OVER running_total AS second_default_frame,
       MAX(CASE WHEN rn = 2 THEN amount END) OVER ()            AS second_full_frame
FROM numbered
WINDOW running_total AS (ORDER BY sale_date ROWS UNBOUNDED PRECEDING)
ORDER BY sale_date;

-- 6. Second-to-last value per region. Oracle writes NTH_VALUE(x, 2) FROM LAST; here,
--    number the rows newest first and keep rn = 2.
-- check: second_to_last
WITH numbered AS (
    SELECT region, sale_date, amount,
           ROW_NUMBER() OVER (PARTITION BY region ORDER BY sale_date DESC) AS rn
    FROM daily_sales
)
SELECT region, sale_date AS second_last_day, amount AS second_last_amount
FROM numbered
WHERE rn = 2
ORDER BY region;

-- 7. The ROW_NUMBER way to get the nth row (portable, and the usual SQL Server idiom):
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

-- 8. IGNORE NULLS (SQL Server 2022 and later): "carry the last known reading forward".
--    LAST_VALUE(x) IGNORE NULLS skips the NULLs in the frame; the frame must end at the
--    current row, or it would look into the future.
CREATE TABLE sensor_readings (
    reading_day INTEGER PRIMARY KEY,
    temperature INTEGER
);
INSERT INTO sensor_readings VALUES (1, 21), (2, NULL), (3, NULL), (4, 24), (5, NULL), (6, 19), (7, NULL);

-- check: fill_forward
SELECT reading_day,
       temperature,
       LAST_VALUE(temperature) IGNORE NULLS OVER (ORDER BY reading_day
                                                  ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS last_known
FROM sensor_readings
ORDER BY reading_day;

-- 9. The previous NON-NULL reading: LAG ... IGNORE NULLS walks back over NULL rows.
-- check: previous_known
SELECT reading_day,
       temperature,
       LAG(temperature) IGNORE NULLS OVER (ORDER BY reading_day) AS prev_known
FROM sensor_readings
ORDER BY reading_day;
