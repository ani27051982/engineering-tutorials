-- Setup and data types (SQL Server)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/datatypes DB=sqlserver   (from databases/)
-- By hand: sqlcmd -I -S localhost,1433 -U sa -P Tutorial_Pass1 -C, CREATE DATABASE lesson; GO,
--          then sqlcmd ... -d lesson -i ../seed/sqlserver.sql,sqlserver.sql
--          Each statement marked expect-error sits in its own GO batch, because some
--          errors (conversions, compile errors) abort the rest of a batch.
--
-- What it teaches: CREATE TABLE with a sensible type for every column, identity columns,
-- DEFAULT / NOT NULL / CHECK / UNIQUE, exact DECIMAL versus binary floating point, text
-- lengths in characters and bytes, dates, timestamps and time zones, BOOLEAN, and the
-- implicit conversions that surprise people when they move between databases.

-- 1. A table with a deliberate type for each column.
--    IDENTITY(seed, step) is SQL Server's auto-number (a SEQUENCE object also exists).
--    DECIMAL(10,2) for money (exact; avoid the MONEY type, whose division rounds to 4
--    places), FLOAT for measurements (approximate). NVARCHAR stores UTF-16 (2 bytes per
--    character) and is the safe choice for names; VARCHAR is single-byte code page text
--    unless the column has a UTF-8 collation. NVARCHAR(MAX) replaces the deprecated NTEXT.
--    DATETIME2 replaces DATETIME (precise to 100 ns instead of 1/300 s). BIT for yes/no.
CREATE TABLE product_catalog (
    product_code INT              IDENTITY(1,1) PRIMARY KEY,
    sku          VARCHAR(20)      NOT NULL UNIQUE,
    title        NVARCHAR(100)    NOT NULL,
    description  NVARCHAR(MAX),
    price        DECIMAL(10,2)    NOT NULL CHECK (price >= 0),
    weight_kg    FLOAT,
    stock        INT              DEFAULT 0 NOT NULL CHECK (stock >= 0),
    is_active    BIT              DEFAULT 1 NOT NULL,
    added_on     DATE             DEFAULT CAST(GETDATE() AS DATE) NOT NULL,
    updated_at   DATETIME2(3)     DEFAULT SYSUTCDATETIME() NOT NULL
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
       CASE WHEN added_on = CAST(GETDATE() AS DATE) THEN 'today' ELSE 'other day' END AS added,
       CASE WHEN description IS NULL THEN 'no default: NULL' ELSE description END AS description
FROM product_catalog
ORDER BY sku;

-- The identity values themselves (1, 2, 3 here) are not part of the lesson's checks:
-- a failed insert or a rollback burns numbers, so never rely on identities having no gaps.
-- show: identity_values
SELECT product_code, sku FROM product_catalog ORDER BY product_code;

GO
-- 3. Constraints reject bad rows at the door, whichever program writes them.
-- NOT NULL: title is required.
-- expect-error
INSERT INTO product_catalog (sku, price) VALUES ('BK-002', 45.00);
GO

-- A CHECK constraint: a negative price is refused.
-- expect-error
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-002', 'Designing Data Systems', -1);
GO

-- UNIQUE: the sku is already taken.
-- expect-error
INSERT INTO product_catalog (sku, title, price) VALUES ('BK-001', 'Duplicate', 10);
GO

-- An IDENTITY column refuses a value you supply unless SET IDENTITY_INSERT product_catalog ON
-- (one table per session at a time; meant for data loads).
-- expect-error
INSERT INTO product_catalog (product_code, sku, title, price) VALUES (100, 'BK-009', 'Forced id', 5);
GO

-- 4. Exact versus approximate numbers. Ten payments of 0.10 must add up to exactly 1.00.
--    DECIMAL stores decimal digits; FLOAT stores the nearest binary fraction,
--    and 0.1 has no exact binary form, so the float sum is 0.9999999999999999.
CREATE TABLE payments (
    exact_amount DECIMAL(10,2),
    float_amount FLOAT
);
INSERT INTO payments (exact_amount, float_amount)
SELECT 0.10, 0.10 FROM employees WHERE emp_id <= 10;

-- check: exact_vs_float
SELECT COUNT(*) AS payments,
       SUM(exact_amount) AS exact_total,
       CASE WHEN SUM(exact_amount) = 1 THEN 'equal' ELSE 'not equal' END AS exact_equals_1,
       CASE WHEN SUM(float_amount) = 1 THEN 'equal' ELSE 'not equal' END AS float_equals_1
FROM payments;

-- The same with literals: 0.1 is DECIMAL in SQL Server, CAST(0.1 AS FLOAT) is binary.
-- check: literal_arithmetic
SELECT CASE WHEN 0.1 + 0.2 = 0.3 THEN 'equal' ELSE 'not equal' END AS decimal_sum,
       CASE WHEN CAST(0.1 AS FLOAT) + CAST(0.2 AS FLOAT)
                 = CAST(0.3 AS FLOAT) THEN 'equal' ELSE 'not equal' END AS float_sum;

-- 5. A DECIMAL column rounds extra fractional digits on the way in (half away from zero)
--    and refuses values that do not fit its precision.
CREATE TABLE prices (
    label VARCHAR(12),
    amount DECIMAL(5,2)
);
INSERT INTO prices (label, amount) VALUES ('rounds up', 2.345);
INSERT INTO prices (label, amount) VALUES ('rounds down', 2.344);

-- check: decimal_rounds_on_store
SELECT label, amount FROM prices ORDER BY amount DESC;

GO
-- DECIMAL(5,2) holds at most 999.99 (error 8115, arithmetic overflow).
-- expect-error
INSERT INTO prices (label, amount) VALUES ('too big', 1234.5);
GO

-- SMALLINT is 2 bytes: -32768 to 32767.
CREATE TABLE counters (small_count SMALLINT);
GO
-- expect-error
INSERT INTO counters (small_count) VALUES (40000);
GO

-- 6. Text: LEN counts characters (and ignores TRAILING SPACES), DATALENGTH counts bytes.
--    A VARCHAR column with a _UTF8 collation (SQL Server 2019+) stores UTF-8 like the other
--    databases, so 'é' takes 2 bytes. In NVARCHAR every character takes 2 (or 4) bytes.
CREATE TABLE labels (name VARCHAR(5) COLLATE Latin1_General_100_CI_AS_SC_UTF8);
INSERT INTO labels (name) VALUES (N'café');

-- check: string_lengths
SELECT name, LEN(name) AS characters, DATALENGTH(name) AS bytes FROM labels;

-- show: nvarchar_bytes
SELECT DATALENGTH(N'café') AS nvarchar_bytes, LEN('café   ') AS len_ignores_trailing_spaces;

GO
-- Too long for VARCHAR(5): error 2628 "String or binary data would be truncated"
-- (with SET ANSI_WARNINGS OFF it would silently cut the text; keep it ON).
-- expect-error
INSERT INTO labels (name) VALUES ('croissant');
GO

-- The byte trap: n in VARCHAR(n) counts BYTES, also with a UTF-8 collation. 'cafés' has 5
-- characters but 6 bytes, so it does not fit in VARCHAR(5). NVARCHAR(n) counts 2-byte units,
-- enough for one character each in almost every language (an emoji takes two).
-- expect-error
INSERT INTO labels (name) VALUES (N'cafés');
GO

-- Without a UTF-8 collation VARCHAR keeps only the characters of one code page and turns the
-- others into '?', with no error: the text is lost.
-- check: varchar_code_page
SELECT CAST(N'Прага' COLLATE Latin1_General_CI_AS AS VARCHAR(10)) AS stored_as;

-- 7. '' and NULL are different values in PostgreSQL, MySQL and SQL Server.
--    Oracle stores '' as NULL: see expected.oracle.json and the Oracle script.
-- check: empty_string
SELECT CASE WHEN '' IS NULL THEN 'empty string is NULL' ELSE 'empty string is a value' END AS empty_string;

-- 8. Dates. SQL Server has no DATE '...' literal and no + on DATE: use DATEADD and
--    DATEDIFF. An ISO 'YYYY-MM-DD' string converts to DATE whatever the language setting.
--    Gotcha: DATEDIFF counts boundaries crossed, so DATEDIFF(year, '2024-12-31', '2025-01-01') is 1.
--    Adding a month to 31 January clamps to the last day of February (leap year here).
-- check: date_arithmetic
SELECT DATEADD(day, 1, CAST('2024-02-28' AS DATE))               AS next_day,
       DATEDIFF(day, '2024-02-28', '2024-03-01')                 AS days_between,
       DATEADD(month, 1, CAST('2024-01-31' AS DATE))             AS one_month_later;

-- 9. A whole-second type ROUNDS fractional seconds: 23:59:59.999 becomes midnight of the
--    NEXT day. This is why "BETWEEN day AND day 23:59:59.999" is a bug; use a half-open
--    range: >= day AND < next day.
-- check: fractional_seconds_round
SELECT CAST('2025-01-01 23:59:59.999' AS DATETIME2(0)) AS rounded;

-- The old DATETIME type is only precise to 1/300 s and rounds .999 up too, which is the
-- classic "WHERE created <= '2025-01-01 23:59:59.999' includes the next midnight" bug.
-- show: old_datetime_rounds
SELECT CONVERT(VARCHAR(23), CAST('2025-01-01 23:59:59.999' AS DATETIME), 121) AS from_999,
       CONVERT(VARCHAR(23), CAST('2025-01-01 23:59:59.998' AS DATETIME), 121) AS from_998;

-- 10. Time zones. DATETIMEOFFSET stores a time plus its UTC offset. AT TIME ZONE converts
--     it to a zone, with daylight saving applied, using WINDOWS zone names (see
--     sys.time_zone_info): London moved to BST at 01:00 UTC on 30 March 2025, so 01:30 UTC
--     is 02:30 local. The CAST to DATETIME2 keeps the local wall-clock time.
-- check: time_zone_conversion
SELECT CAST(CAST('2025-03-30 01:30:00 +00:00' AS DATETIMEOFFSET) AT TIME ZONE 'GMT Standard Time'   AS DATETIME2(0)) AS london_local,
       CAST(CAST('2025-01-15 09:00:00 +00:00' AS DATETIMEOFFSET) AT TIME ZONE 'India Standard Time' AS DATETIME2(0)) AS kolkata_local;

-- 11. SQL Server has no BOOLEAN type and no TRUE/FALSE literals: BIT holds 1, 0 or NULL,
--     and a BIT column is not a condition by itself, so write WHERE enabled = 1.
CREATE TABLE feature_flags (
    flag_name VARCHAR(30) PRIMARY KEY,
    enabled   BIT NOT NULL
);
INSERT INTO feature_flags (flag_name, enabled) VALUES ('dark_mode', 1), ('beta_search', 0), ('new_checkout', 1);

-- check: boolean_filter
SELECT flag_name, enabled FROM feature_flags WHERE enabled = 1 ORDER BY flag_name;

-- Any non-zero number converts to 1 (and the strings 'TRUE'/'FALSE' convert too).
INSERT INTO feature_flags (flag_name, enabled) VALUES ('typo', 2);
-- show: bit_from_number
SELECT flag_name, enabled FROM feature_flags WHERE flag_name = 'typo';

-- 12. Implicit conversion. Text compares character by character, so '10' < '9'.
-- check: text_vs_number_order
SELECT CASE WHEN '10' < '9' THEN 'as text 10 < 9' ELSE 'as text 10 > 9' END AS text_compare,
       CASE WHEN 10 < 9 THEN 'as numbers 10 < 9' ELSE 'as numbers 10 > 9' END AS number_compare;

-- A quoted number is converted to the column's type, so this finds employee 7...
-- check: quoted_number_ok
SELECT emp_id, first_name FROM employees WHERE emp_id = '7';

GO
-- ...but text that is not a number is error 245 (conversion failed), never a silent 7
-- (MySQL returns a row). TRY_CAST('7abc' AS INT) returns NULL instead of failing.
-- expect-error
SELECT emp_id, first_name FROM employees WHERE emp_id = '7abc';
GO

-- 13. Integer divided by integer is integer division in SQL Server and PostgreSQL (3);
--     MySQL and Oracle return 3.5 (see their expected.<db>.json). Make one side decimal
--     when you want the fraction: the portable column below is 3.5 everywhere.
-- check: integer_division
SELECT 7 / 2 AS native_division,
       CAST(7 AS DECIMAL(10,2)) / 2 AS portable_division;
