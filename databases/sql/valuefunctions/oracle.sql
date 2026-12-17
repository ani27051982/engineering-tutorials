-- Value window functions: LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE (Oracle)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/valuefunctions DB=oracle   (from databases/)
-- By hand: sqlplus user/pass@//localhost/FREEPDB1 @../seed/oracle.sql, then @oracle.sql.
--
-- A value function returns a value taken from ANOTHER row of the window: the row before
-- (LAG), the row after (LEAD), or the first / last / nth row of the window frame. The
-- ranking functions (see ../ranking) number rows; these ones look sideways at neighbours.
-- Oracle has the fullest support of the four: IGNORE NULLS on all five functions and
-- NTH_VALUE ... FROM FIRST / FROM LAST.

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
WHERE sale_date <= DATE '2025-01-03'
ORDER BY region, sale_date;

-- 3. Previous and next order of the same customer: the classic "time between purchases".
--    order_id breaks ties when a customer orders twice on one day. DATE - DATE is a
--    number of days in Oracle (a fraction when the dates carry a time).
-- check: previous_order_per_customer
SELECT customer_id,
       order_id,
       order_date,
       LAG(order_date)  OVER (PARTITION BY customer_id ORDER BY order_date, order_id) AS prev_order_date,
       order_date - LAG(order_date) OVER (PARTITION BY customer_id ORDER BY order_date, order_id) AS days_since_prev,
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
--    A named WINDOW clause (Oracle 21c and later) avoids repeating the frame.
-- check: nth_value_frame
SELECT sale_date,
       amount,
       NTH_VALUE(amount, 2) OVER (ORDER BY sale_date) AS second_default_frame,
       NTH_VALUE(amount, 2) OVER whole_month          AS second_full_frame
FROM daily_sales
WHERE region = 'North' AND sale_date <= DATE '2025-01-06'
WINDOW whole_month AS (ORDER BY sale_date ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING)
ORDER BY sale_date;

-- 6. Second-to-last value per region. Only Oracle can count from the end:
--    NTH_VALUE(x, 2) FROM LAST (FROM FIRST is the default). The other databases reverse
--    the ORDER BY instead. DISTINCT collapses the identical per-row values.
-- check: second_to_last
SELECT DISTINCT region,
       NTH_VALUE(sale_date, 2) FROM LAST OVER (PARTITION BY region ORDER BY sale_date
                                     ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS second_last_day,
       NTH_VALUE(amount, 2) FROM LAST    OVER (PARTITION BY region ORDER BY sale_date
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
--    LAST_VALUE(x IGNORE NULLS) skips the NULLs in the frame; the frame must end at the
--    current row (the default frame does), or it would look into the future.
--    Oracle also accepts LAST_VALUE(x) IGNORE NULLS, the standard spelling.
CREATE TABLE sensor_readings (
    reading_day INTEGER PRIMARY KEY,
    temperature INTEGER
);
INSERT INTO sensor_readings VALUES (1, 21), (2, NULL), (3, NULL), (4, 24), (5, NULL), (6, 19), (7, NULL);
COMMIT;

-- check: fill_forward
SELECT reading_day,
       temperature,
       LAST_VALUE(temperature IGNORE NULLS) OVER (ORDER BY reading_day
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
