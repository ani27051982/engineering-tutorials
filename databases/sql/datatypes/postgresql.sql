-- Setup and data types (PostgreSQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/datatypes DB=postgresql   (from databases/)
-- By hand: psql "host=localhost port=5432 dbname=tutorial user=tutorial"
--          then \i ../seed/postgresql.sql and \i postgresql.sql in an empty schema.
--
-- What it teaches: CREATE TABLE with a sensible type for every column, identity columns,
-- DEFAULT / NOT NULL / CHECK / UNIQUE, exact DECIMAL versus binary floating point, text
-- lengths in characters and bytes, dates, timestamps and time zones, BOOLEAN, and the
-- implicit conversions that surprise people when they move between databases.

-- 1. A table with a deliberate type for each column.
--    INTEGER GENERATED ALWAYS AS IDENTITY is the SQL-standard auto-number (PostgreSQL 10+);
--    the older SERIAL still works but is a sequence plus a default, with looser rules.
--    NUMERIC(10,2) for money (exact), DOUBLE PRECISION for measurements (approximate),
--    VARCHAR(n) when a limit is part of the rule, TEXT when it is not (same speed in PostgreSQL),
--    TIMESTAMPTZ for "when did it happen" (an instant, shown in the session's time zone).
CREATE TABLE product_catalog (
    product_code INTEGER GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku          VARCHAR(20)      NOT NULL UNIQUE,
    title        VARCHAR(100)     NOT NULL,
    description  TEXT,
    price        NUMERIC(10,2)    NOT NULL CHECK (price >= 0),
    weight_kg    DOUBLE PRECISION,
    stock        INTEGER          DEFAULT 0 NOT NULL CHECK (stock >= 0),
    is_active    BOOLEAN          DEFAULT TRUE NOT NULL,
    added_on     DATE             DEFAULT CURRENT_DATE NOT NULL,
    updated_at   TIMESTAMPTZ      DEFAULT CURRENT_TIMESTAMP NOT NULL
);

-- 2. Leave a column out of the INSERT and its DEFAULT fills it in (NULL when it has none).
INSERT INTO product_catalog (sku, title, price, weight_kg)
VALUES ('BK-001', 'SQL Pocket Guide', 25.00, 0.3),
       ('EL-003', 'Mechanical Keyboard', 120.00, 1.1),
       ('HM-007', 'Desk Lamp', 35.00, NULL);

-- check: defaults_filled_in
SELECT sku,
       stock,
       is_active,
       CASE WHEN added_on = CURRENT_DATE THEN 'today' ELSE 'other day' END AS added,
       CASE WHEN description IS NULL THEN 'no default: NULL' ELSE description END AS description
FROM product_catalog
ORDER BY sku;

-- The identity values themselves (1, 2, 3 here) are not part of the lesson's checks:
-- a failed insert or a rollback burns numbers, so never rely on identities having no gaps.
-- show: identity_values
SELECT product_code, sku FROM product_catalog ORDER BY product_code;

-- 3. Constraints reject bad rows at the door, whichever program writes them.
-- NOT NULL: title is required.
-- expect-error
INSERT INTO product_catalog (sku, price) VALUES ('BK-002', 45.00);

-- A CHECK constraint: a negative price is refused.
-- expect-error
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-002', 'Designing Data Systems', -1);

-- UNIQUE: the sku is already taken.
-- expect-error
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-001', 'Duplicate', 10);

-- GENERATED ALWAYS refuses a value you supply (BY DEFAULT would accept it and then
-- collide later when the sequence reaches that number). OVERRIDING SYSTEM VALUE forces it.
-- expect-error
INSERT INTO product_catalog (product_code, sku, title, price) VALUES (100, 'BK-009', 'Forced id', 5);

-- 4. Exact versus approximate numbers. Ten payments of 0.10 must add up to exactly 1.00.
--    NUMERIC stores decimal digits; DOUBLE PRECISION stores the nearest binary fraction,
--    and 0.1 has no exact binary form, so the float sum is 0.9999999999999999.
CREATE TABLE payments (
    exact_amount NUMERIC(10,2),
    float_amount DOUBLE PRECISION
);
INSERT INTO payments (exact_amount, float_amount)
SELECT 0.10, 0.10 FROM employees WHERE emp_id <= 10;

-- check: exact_vs_float
SELECT COUNT(*) AS payments,
       SUM(exact_amount) AS exact_total,
       CASE WHEN SUM(exact_amount) = 1 THEN 'equal' ELSE 'not equal' END AS exact_equals_1,
       CASE WHEN SUM(float_amount) = 1 THEN 'equal' ELSE 'not equal' END AS float_equals_1
FROM payments;

-- The same with literals: 0.1 is NUMERIC in PostgreSQL, 0.1::float8 is binary.
-- check: literal_arithmetic
SELECT CASE WHEN 0.1 + 0.2 = 0.3 THEN 'equal' ELSE 'not equal' END AS decimal_sum,
       CASE WHEN CAST(0.1 AS DOUBLE PRECISION) + CAST(0.2 AS DOUBLE PRECISION)
                 = CAST(0.3 AS DOUBLE PRECISION) THEN 'equal' ELSE 'not equal' END AS float_sum;

-- 5. A DECIMAL column rounds extra fractional digits on the way in (half away from zero)
--    and refuses values that do not fit its precision.
CREATE TABLE prices (
    label VARCHAR(12),
    amount NUMERIC(5,2)
);
INSERT INTO prices (label, amount) VALUES ('rounds up', 2.345);
INSERT INTO prices (label, amount) VALUES ('rounds down', 2.344);

-- check: decimal_rounds_on_store
SELECT label, amount FROM prices ORDER BY amount DESC;

-- NUMERIC(5,2) holds at most 999.99.
-- expect-error
INSERT INTO prices (label, amount) VALUES ('too big', 1234.5);

-- SMALLINT is 2 bytes: -32768 to 32767.
CREATE TABLE counters (small_count SMALLINT);
-- expect-error
INSERT INTO counters (small_count) VALUES (40000);

-- 6. Text: limits are in characters, storage is in bytes (UTF-8 here: 'é' takes 2 bytes).
CREATE TABLE labels (name VARCHAR(5));
INSERT INTO labels (name) VALUES ('café');

-- check: string_lengths
SELECT name, LENGTH(name) AS characters, OCTET_LENGTH(name) AS bytes FROM labels;

-- Too long for VARCHAR(5): PostgreSQL raises an error instead of cutting the text.
-- expect-error
INSERT INTO labels (name) VALUES ('croissant');

-- 7. '' and NULL are different values in PostgreSQL, MySQL and SQL Server.
--    Oracle stores '' as NULL: see expected.oracle.json and the Oracle script.
-- check: empty_string
SELECT CASE WHEN '' IS NULL THEN 'empty string is NULL' ELSE 'empty string is a value' END AS empty_string;

-- 8. Dates. DATE + integer adds days; DATE - DATE is a number of days.
--    Adding a month to 31 January clamps to the last day of February (leap year here).
-- check: date_arithmetic
SELECT DATE '2024-02-28' + 1                                     AS next_day,
       DATE '2024-03-01' - DATE '2024-02-28'                     AS days_between,
       CAST(DATE '2024-01-31' + INTERVAL '1 month' AS DATE)      AS one_month_later;

-- 9. A whole-second type ROUNDS fractional seconds: 23:59:59.999 becomes midnight of the
--    NEXT day. This is why "BETWEEN day AND day 23:59:59.999" is a bug; use a half-open
--    range: >= day AND < next day.
-- check: fractional_seconds_round
SELECT CAST(TIMESTAMP '2025-01-01 23:59:59.999' AS TIMESTAMP(0)) AS rounded;

-- 10. Time zones. TIMESTAMPTZ stores an instant (as UTC); AT TIME ZONE turns it into the
--     local wall-clock time of a named zone, with daylight saving applied: London moved to
--     BST at 01:00 UTC on 30 March 2025, so 01:30 UTC is 02:30 local. Use zone names, not
--     fixed offsets like '+01:00', or daylight saving is ignored.
-- check: time_zone_conversion
SELECT (TIMESTAMPTZ '2025-03-30 01:30:00+00') AT TIME ZONE 'Europe/London' AS london_local,
       (TIMESTAMPTZ '2025-01-15 09:00:00+00') AT TIME ZONE 'Asia/Kolkata'  AS kolkata_local;

-- 11. BOOLEAN is a real type: TRUE, FALSE or NULL, and usable directly as a condition.
CREATE TABLE feature_flags (
    flag_name VARCHAR(30) PRIMARY KEY,
    enabled   BOOLEAN NOT NULL
);
INSERT INTO feature_flags (flag_name, enabled) VALUES ('dark_mode', TRUE), ('beta_search', FALSE), ('new_checkout', TRUE);

-- check: boolean_filter
SELECT flag_name, enabled FROM feature_flags WHERE enabled ORDER BY flag_name;

-- PostgreSQL refuses a number where a boolean is required (MySQL would store 2).
-- expect-error
INSERT INTO feature_flags (flag_name, enabled) VALUES ('typo', 2);

-- 12. Implicit conversion. Text compares character by character, so '10' < '9'.
-- check: text_vs_number_order
SELECT CASE WHEN '10' < '9' THEN 'as text 10 < 9' ELSE 'as text 10 > 9' END AS text_compare,
       CASE WHEN 10 < 9 THEN 'as numbers 10 < 9' ELSE 'as numbers 10 > 9' END AS number_compare;

-- A quoted number is converted to the column's type, so this finds employee 7...
-- check: quoted_number_ok
SELECT emp_id, first_name FROM employees WHERE emp_id = '7';

-- ...but text that is not a number is an error, never a silent 7 (MySQL returns a row).
-- expect-error
SELECT emp_id, first_name FROM employees WHERE emp_id = '7abc';

-- 13. Integer divided by integer is integer division in PostgreSQL and SQL Server (3);
--     MySQL and Oracle return 3.5 (see their expected.<db>.json). Make one side decimal
--     when you want the fraction: the portable column below is 3.5 everywhere.
-- check: integer_division
SELECT 7 / 2 AS native_division,
       CAST(7 AS DECIMAL(10,2)) / 2 AS portable_division;
