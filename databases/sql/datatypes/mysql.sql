-- Setup and data types (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/datatypes DB=mysql   (from databases/)
-- By hand: mysql -h 127.0.0.1 -P 3306 -u root -p, then CREATE DATABASE lesson; and
--          mysql --force -h 127.0.0.1 -u root -p lesson < ../seed/mysql.sql (then < mysql.sql).
--          --force: the statements marked expect-error fail on purpose; without it the
--          mysql client stops at the first error.
--
-- What it teaches: CREATE TABLE with a sensible type for every column, identity columns,
-- DEFAULT / NOT NULL / CHECK / UNIQUE, exact DECIMAL versus binary floating point, text
-- lengths in characters and bytes, dates, timestamps and time zones, BOOLEAN, and the
-- implicit conversions that surprise people when they move between databases.

-- 1. A table with a deliberate type for each column.
--    AUTO_INCREMENT is MySQL's auto-number (one per table, and it must be part of a key).
--    DECIMAL(10,2) for money (exact), DOUBLE for measurements (approximate),
--    VARCHAR(n) for short text, TEXT for long text (TEXT cannot be fully indexed and, before
--    8.0.13, could have no DEFAULT). An expression DEFAULT needs parentheses: (CURRENT_DATE).
--    DATETIME(3) stores wall-clock time with milliseconds; ON UPDATE refreshes it on every
--    UPDATE, a MySQL extension the other databases do with a trigger.
CREATE TABLE product_catalog (
    product_code INT              AUTO_INCREMENT PRIMARY KEY,
    sku          VARCHAR(20)      NOT NULL UNIQUE,
    title        VARCHAR(100)     NOT NULL,
    description  TEXT,
    price        DECIMAL(10,2)    NOT NULL CHECK (price >= 0),
    weight_kg    DOUBLE,
    stock        INT              DEFAULT 0 NOT NULL CHECK (stock >= 0),
    is_active    BOOLEAN          DEFAULT TRUE NOT NULL,
    added_on     DATE             DEFAULT (CURRENT_DATE) NOT NULL,
    updated_at   DATETIME(3)      DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) NOT NULL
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

-- A CHECK constraint: a negative price is refused (MySQL parsed and IGNORED CHECK before 8.0.16).
-- expect-error
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-002', 'Designing Data Systems', -1);

-- UNIQUE: the sku is already taken.
-- expect-error
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-001', 'Duplicate', 10);

-- AUTO_INCREMENT accepts a value you supply, and the counter jumps past it: the next
-- automatic id is 101. PostgreSQL and Oracle (GENERATED ALWAYS) and SQL Server
-- (without SET IDENTITY_INSERT ON) refuse the explicit value instead.
INSERT INTO product_catalog (product_code, sku, title, price) VALUES (100, 'BK-009', 'Forced id', 5);
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-010', 'After the jump', 5);
-- show: identity_after_explicit_value
SELECT product_code, sku FROM product_catalog WHERE product_code >= 100 ORDER BY product_code;

-- 4. Exact versus approximate numbers. Ten payments of 0.10 must add up to exactly 1.00.
--    DECIMAL stores decimal digits; DOUBLE (and FLOAT) store the nearest binary fraction,
--    and 0.1 has no exact binary form, so the float sum is 0.9999999999999999.
CREATE TABLE payments (
    exact_amount DECIMAL(10,2),
    float_amount DOUBLE
);
INSERT INTO payments (exact_amount, float_amount)
SELECT 0.10, 0.10 FROM employees WHERE emp_id <= 10;

-- check: exact_vs_float
SELECT COUNT(*) AS payments,
       SUM(exact_amount) AS exact_total,
       CASE WHEN SUM(exact_amount) = 1 THEN 'equal' ELSE 'not equal' END AS exact_equals_1,
       CASE WHEN SUM(float_amount) = 1 THEN 'equal' ELSE 'not equal' END AS float_equals_1
FROM payments;

-- The same with literals: 0.1 is DECIMAL in MySQL, CAST(0.1 AS DOUBLE) is binary (8.0.17+).
-- check: literal_arithmetic
SELECT CASE WHEN 0.1 + 0.2 = 0.3 THEN 'equal' ELSE 'not equal' END AS decimal_sum,
       CASE WHEN CAST(0.1 AS DOUBLE) + CAST(0.2 AS DOUBLE)
                 = CAST(0.3 AS DOUBLE) THEN 'equal' ELSE 'not equal' END AS float_sum;

-- 5. A DECIMAL column rounds extra fractional digits on the way in (half away from zero)
--    and refuses values that do not fit its precision (in strict mode, the default since 5.7;
--    without STRICT_TRANS_TABLES MySQL stores 999.99 with only a warning).
CREATE TABLE prices (
    label VARCHAR(12),
    amount DECIMAL(5,2)
);
INSERT INTO prices (label, amount) VALUES ('rounds up', 2.345);
INSERT INTO prices (label, amount) VALUES ('rounds down', 2.344);

-- check: decimal_rounds_on_store
SELECT label, amount FROM prices ORDER BY amount DESC;

-- DECIMAL(5,2) holds at most 999.99.
-- expect-error
INSERT INTO prices (label, amount) VALUES ('too big', 1234.5);

-- SMALLINT is 2 bytes: -32768 to 32767.
CREATE TABLE counters (small_count SMALLINT);
-- expect-error
INSERT INTO counters (small_count) VALUES (40000);

-- 6. Text: limits are in characters, storage is in bytes (utf8mb4: 'é' takes 2 bytes).
--    Gotcha: MySQL's LENGTH() counts BYTES; CHAR_LENGTH() counts characters.
CREATE TABLE labels (name VARCHAR(5));
INSERT INTO labels (name) VALUES ('café');

-- check: string_lengths
SELECT name, CHAR_LENGTH(name) AS characters, LENGTH(name) AS bytes FROM labels;

-- Too long for VARCHAR(5): an error in strict mode (without it MySQL cuts to 'crois').
-- expect-error
INSERT INTO labels (name) VALUES ('croissant');

-- 7. '' and NULL are different values in PostgreSQL, MySQL and SQL Server.
--    Oracle stores '' as NULL: see expected.oracle.json and the Oracle script.
-- check: empty_string
SELECT CASE WHEN '' IS NULL THEN 'empty string is NULL' ELSE 'empty string is a value' END AS empty_string;

-- 8. Dates. Add days with + INTERVAL n DAY and count them with DATEDIFF(later, earlier).
--    Gotcha: DATE '2024-02-28' + 1 is the NUMBER 20240229, not a date.
--    Adding a month to 31 January clamps to the last day of February (leap year here).
-- check: date_arithmetic
SELECT DATE '2024-02-28' + INTERVAL 1 DAY                        AS next_day,
       DATEDIFF(DATE '2024-03-01', DATE '2024-02-28')            AS days_between,
       DATE '2024-01-31' + INTERVAL 1 MONTH                      AS one_month_later;

-- 9. A whole-second type ROUNDS fractional seconds: 23:59:59.999 becomes midnight of the
--    NEXT day. This is why "BETWEEN day AND day 23:59:59.999" is a bug; use a half-open
--    range: >= day AND < next day.
-- check: fractional_seconds_round
-- (Set sql_mode TIME_TRUNCATE_FRACTIONAL to truncate instead of round.)
SELECT CAST(TIMESTAMP '2025-01-01 23:59:59.999' AS DATETIME) AS rounded;

-- 10. Time zones. MySQL has no "timestamp with time zone" type: DATETIME is wall-clock
--     time with no zone, TIMESTAMP is stored as UTC and converted from/to the session's
--     time_zone (and only covers 1970 to 2038). CONVERT_TZ moves a value between zones with
--     daylight saving applied: London moved to BST at 01:00 UTC on 30 March 2025, so
--     01:30 UTC is 02:30 local. Named zones need the time zone tables loaded
--     (mysql_tzinfo_to_sql); without them CONVERT_TZ quietly returns NULL.
-- check: time_zone_conversion
SELECT CONVERT_TZ(TIMESTAMP '2025-03-30 01:30:00', 'UTC', 'Europe/London') AS london_local,
       CONVERT_TZ(TIMESTAMP '2025-01-15 09:00:00', 'UTC', 'Asia/Kolkata')  AS kolkata_local;

-- 11. BOOLEAN is only a synonym for TINYINT(1): TRUE is 1, FALSE is 0, and any number fits.
CREATE TABLE feature_flags (
    flag_name VARCHAR(30) PRIMARY KEY,
    enabled   BOOLEAN NOT NULL
);
INSERT INTO feature_flags (flag_name, enabled) VALUES ('dark_mode', TRUE), ('beta_search', FALSE), ('new_checkout', TRUE);

-- check: boolean_filter
SELECT flag_name, enabled FROM feature_flags WHERE enabled ORDER BY flag_name;

-- So a "boolean" happily stores 2, and WHERE enabled = TRUE (= 1) no longer finds it.
-- Add CHECK (enabled IN (0, 1)) if the column must stay a real yes/no.
INSERT INTO feature_flags (flag_name, enabled) VALUES ('typo', 2);
-- show: boolean_is_tinyint
SELECT flag_name, enabled, enabled = TRUE AS equals_true FROM feature_flags WHERE flag_name = 'typo';

-- 12. Implicit conversion. Text compares character by character, so '10' < '9'.
-- check: text_vs_number_order
SELECT CASE WHEN '10' < '9' THEN 'as text 10 < 9' ELSE 'as text 10 > 9' END AS text_compare,
       CASE WHEN 10 < 9 THEN 'as numbers 10 < 9' ELSE 'as numbers 10 > 9' END AS number_compare;

-- A quoted number is converted to the column's type, so this finds employee 7...
-- check: quoted_number_ok
SELECT emp_id, first_name FROM employees WHERE emp_id = '7';

-- ...and so does '7abc': MySQL converts the leading digits, drops the rest with only a
-- warning, and returns Priya. The other three databases raise an error. The same rule
-- makes WHERE email = 0 match every email that does not start with a digit.
-- show: silent_string_to_number
SELECT emp_id, first_name FROM employees WHERE emp_id = '7abc';

-- 13. Integer divided by integer: / always returns a decimal in MySQL (3.5000), like Oracle;
--     PostgreSQL and SQL Server return 3 (MySQL's own integer division is DIV). Make one side decimal
--     when you want the fraction: the portable column below is 3.5 everywhere.
-- check: integer_division
SELECT 7 / 2 AS native_division,
       CAST(7 AS DECIMAL(10,2)) / 2 AS portable_division;
