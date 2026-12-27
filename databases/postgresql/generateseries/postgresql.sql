-- generate_series in PostgreSQL: numbers, dates, calendars and filling gaps
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/generateseries DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema.
--
-- generate_series(start, stop [, step]) is a set-returning function: it produces rows,
-- so it can stand in FROM like a table. It is how PostgreSQL makes a calendar, a list of
-- numbers or a block of test data without a helper table. The shared daily_sales table
-- has gaps (North has no rows on 4, 5 and 9 January), which section 6 fills.

-- Time-zone dependent examples below must not depend on the server's setting.
SET TimeZone = 'UTC';

-- 1. Integers. Both ends are included; the step may be negative; if the step points
--    away from stop, the result is simply empty.
-- check: integers
SELECT (SELECT array_agg(n) FROM generate_series(1, 5) n)          AS one_to_five,
       (SELECT array_agg(n) FROM generate_series(10, 0, -3) n)     AS ten_down_by_3,
       (SELECT COUNT(*)     FROM generate_series(5, 1) n)          AS wrong_direction;

-- 2. numeric steps work too (no floating point drift: numeric is exact).
-- check: numeric_steps
SELECT x FROM generate_series(0, 1, 0.25) AS x ORDER BY x;

-- 3. WITH ORDINALITY numbers the generated rows, handy when the value is a date.
-- check: with_ordinality
SELECT d::date AS day, n
FROM generate_series(DATE '2025-01-30', DATE '2025-02-02', interval '1 day') WITH ORDINALITY AS g(d, n)
ORDER BY n;

-- 4. Dates. There is no date version of generate_series: dates are promoted to timestamptz
--    (midnight in the session's time zone), so cast the result back with ::date. Monthly
--    steps from the 31st are a trap: each step adds one month to the PREVIOUS value, so once
--    February clips the day to 28 it stays 28. Multiplying the step by a counter from the start date does not drift.
-- check: type_of_a_date_series
SELECT DISTINCT pg_typeof(d)::text AS from_dates
FROM generate_series(DATE '2025-01-01', DATE '2025-01-02', interval '1 day') AS d;

-- check: month_end_trap
SELECT g.n,
       (DATE '2025-01-31' + (g.n - 1) * interval '1 month')::date AS from_start,
       s.d::date                                                   AS cumulative
FROM generate_series(1, 4) AS g(n)
JOIN (SELECT d, ROW_NUMBER() OVER (ORDER BY d) AS n
      FROM generate_series(DATE '2025-01-31', DATE '2025-04-30', interval '1 month') AS d) s
  ON s.n = g.n
ORDER BY g.n;

-- 5. Months as first days: date_trunc the start, step by a month: no clipping.
-- check: first_of_month
SELECT d::date AS month_start, (d + interval '1 month - 1 day')::date AS month_end
FROM generate_series(date_trunc('month', DATE '2024-11-15'), DATE '2025-02-01', interval '1 month') AS d
ORDER BY d;

-- 6. Filling gaps. Build every (day, region) pair from a generated calendar and the list
--    of regions, then LEFT JOIN the real rows: missing days show up with 0.
-- check: filled_daily_sales
SELECT c.day, r.region, COALESCE(s.amount, 0) AS amount, (s.amount IS NULL) AS was_missing
FROM generate_series(DATE '2025-01-01', DATE '2025-01-10', interval '1 day') AS g(d)
CROSS JOIN LATERAL (SELECT g.d::date AS day) c
CROSS JOIN (SELECT DISTINCT region FROM daily_sales) r
LEFT JOIN daily_sales s ON s.sale_date = c.day AND s.region = r.region
WHERE r.region = 'North'
ORDER BY c.day, r.region;

-- 7. Why it matters: a 3-day moving average over ROWS is wrong when days are missing,
--    because "the 2 previous rows" can be 5 days back. Over the filled calendar it is right.
-- check: moving_average_gaps
WITH filled AS (
    SELECT g.d::date AS day, COALESCE(s.amount, 0) AS amount
    FROM generate_series(DATE '2025-01-01', DATE '2025-01-10', interval '1 day') g(d)
    LEFT JOIN daily_sales s ON s.sale_date = g.d::date AND s.region = 'North'
), raw AS (
    SELECT sale_date, ROUND(AVG(amount) OVER (ORDER BY sale_date ROWS BETWEEN 2 PRECEDING AND CURRENT ROW), 2) AS avg_rows
    FROM daily_sales WHERE region = 'North'
)
SELECT f.day, f.amount,
       ROUND(AVG(f.amount) OVER (ORDER BY f.day ROWS BETWEEN 2 PRECEDING AND CURRENT ROW), 2) AS avg_3_days,
       r.avg_rows AS avg_3_rows_with_gaps
FROM filled f
LEFT JOIN raw r ON r.sale_date = f.day
ORDER BY f.day;

-- 8. Finding the missing days (an anti-join against the calendar).
-- check: missing_days
SELECT r.region, g.d::date AS missing_day
FROM generate_series(DATE '2025-01-01', DATE '2025-01-14', interval '1 day') g(d)
CROSS JOIN (VALUES ('North'), ('South')) r(region)
WHERE NOT EXISTS (SELECT 1 FROM daily_sales s WHERE s.sale_date = g.d::date AND s.region = r.region)
ORDER BY r.region, missing_day;

-- 9. Hours and time zones. With timestamptz, '1 day' means "same wall-clock time next day"
--    in the session time zone (UTC here). PostgreSQL 16+ takes a fourth argument, the time
--    zone to do the arithmetic in. Across the UK clock change (30 March 2025) the London
--    version keeps noon local time, so one step is 23 hours long. The three-argument
--    version adds 24 hours in UTC: it drifts to 13:00 London time and, because the third
--    value (31 March 13:00) is past the stop value, it even loses the last day.
-- check: time_zone_steps
SELECT (t AT TIME ZONE 'Europe/London')::text                      AS london_local,
       (t - lag(t) OVER (ORDER BY t))::text                         AS step
FROM generate_series(TIMESTAMPTZ '2025-03-29 12:00 Europe/London',
                     TIMESTAMPTZ '2025-03-31 12:00 Europe/London',
                     interval '1 day', 'Europe/London') AS t
ORDER BY t;

-- check: utc_steps
SELECT (t AT TIME ZONE 'Europe/London')::text AS london_local
FROM generate_series(TIMESTAMPTZ '2025-03-29 12:00 Europe/London',
                     TIMESTAMPTZ '2025-03-31 12:00 Europe/London',
                     interval '1 day') AS t
ORDER BY t;

-- 10. Test data in one statement: 1000 deterministic rows from arithmetic on the counter.
CREATE TABLE sensor_readings AS
SELECT n AS reading_id,
       TIMESTAMP '2025-01-01 00:00' + (n - 1) * interval '15 minutes' AS taken_at,
       'sensor-' || (n % 4 + 1)                                     AS sensor,
       20 + (n * 37 % 100) / 10.0                                   AS temperature
FROM generate_series(1, 1000) AS n;

-- check: test_data_summary
SELECT sensor, COUNT(*) AS readings, MIN(taken_at)::text AS first_at, MAX(taken_at)::text AS last_at,
       ROUND(AVG(temperature), 2) AS avg_temp
FROM sensor_readings
GROUP BY sensor
ORDER BY sensor;

-- 11. Bucketing with a generated grid: readings per 6-hour bucket on 2 January,
--     including any bucket that would be empty.
-- check: buckets
SELECT b::text AS bucket_start, COUNT(r.reading_id) AS readings
FROM generate_series(TIMESTAMP '2025-01-02 00:00', TIMESTAMP '2025-01-02 18:00', interval '6 hours') AS b
LEFT JOIN sensor_readings r ON r.taken_at >= b AND r.taken_at < b + interval '6 hours'
GROUP BY b
ORDER BY b;

-- 12. In the SELECT list a set-returning function multiplies rows; two of them run in
--     lockstep (since PostgreSQL 10), padding the shorter with NULL. Prefer FROM: it is
--     clearer and is the only form that takes WITH ORDINALITY.
-- check: srf_in_select
SELECT generate_series(1, 3) AS a, generate_series(1, 2) AS b;

RESET TimeZone;
