-- Schema design: keys, constraints and normalization (MySQL)
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=sql/schemadesign DB=mysql   (from databases/)
-- By hand: mysql db < ../seed/mysql.sql; mysql db < mysql.sql.
--
-- The lesson starts from one wide "spreadsheet" table of course enrolments, shows the
-- update anomaly that redundancy causes, then splits it into normalized tables protected by
-- PRIMARY KEY, FOREIGN KEY, UNIQUE, CHECK, NOT NULL and DEFAULT constraints, breaks each
-- constraint on purpose, and finally reads the constraints back from the catalog.

-- 1. The denormalized starting point. It is already in 1NF (one value per cell, no
--    "phones = '555-1, 555-2'" lists), but its key is (student_id, course_code) and:
--    * student_name and advisor_* depend on student_id only      -> breaks 2NF
--    * course_title and credits depend on course_code only        -> breaks 2NF
--    * advisor_phone depends on advisor_name, not on the key      -> breaks 3NF (transitive)
CREATE TABLE enrolment_sheet (
    student_id    INTEGER      NOT NULL,
    student_name  VARCHAR(50)  NOT NULL,
    advisor_name  VARCHAR(50)  NOT NULL,
    advisor_phone VARCHAR(20)  NOT NULL,
    course_code   VARCHAR(10)  NOT NULL,
    course_title  VARCHAR(50)  NOT NULL,
    credits       INTEGER      NOT NULL,
    grade         CHAR(1),
    PRIMARY KEY (student_id, course_code)
);

INSERT INTO enrolment_sheet VALUES (1001, 'Ana',  'Dr Gupta',  '555-0101', 'DB101',   'Databases',      4, 'A');
INSERT INTO enrolment_sheet VALUES (1001, 'Ana',  'Dr Gupta',  '555-0101', 'ALG201',  'Algorithms',     4, 'B');
INSERT INTO enrolment_sheet VALUES (1002, 'Ben',  'Dr Gupta',  '555-0101', 'DB101',   'Databases',      4, 'B');
INSERT INTO enrolment_sheet VALUES (1002, 'Ben',  'Dr Gupta',  '555-0101', 'NET150',  'Networks',       3, 'A');
INSERT INTO enrolment_sheet VALUES (1003, 'Chen', 'Dr Okafor', '555-0102', 'DB101',   'Databases',      4, 'C');
INSERT INTO enrolment_sheet VALUES (1003, 'Chen', 'Dr Okafor', '555-0102', 'ALG201',  'Algorithms',     4, 'A');
INSERT INTO enrolment_sheet VALUES (1003, 'Chen', 'Dr Okafor', '555-0102', 'MATH110', 'Linear Algebra', 3, 'B');
INSERT INTO enrolment_sheet VALUES (1004, 'Dina', 'Dr Okafor', '555-0102', 'NET150',  'Networks',       3, NULL);

-- 2. Redundancy: every fact about a course is stored once per enrolment.
-- check: stored_copies
SELECT course_code, COUNT(*) AS copies_of_title
FROM enrolment_sheet
GROUP BY course_code
ORDER BY course_code;

-- 3. The update anomaly: rename the course on one row only and the table now holds two
--    "truths". Nothing in this design can stop it, because the title is not stored once.
UPDATE enrolment_sheet SET course_title = 'Database Systems'
WHERE student_id = 1001 AND course_code = 'DB101';

-- check: update_anomaly
SELECT course_code, COUNT(DISTINCT course_title) AS different_titles
FROM enrolment_sheet
GROUP BY course_code
HAVING COUNT(DISTINCT course_title) > 1
ORDER BY course_code;

UPDATE enrolment_sheet SET course_title = 'Databases' WHERE course_code = 'DB101';

-- 4. The normalized design (3NF): one table per thing, one fact in one place.
--    advisors: a SURROGATE key (an identity number with no business meaning), because a
--    name can change and two advisors can share one. MySQL spells identity AUTO_INCREMENT;
--    the column must be (the first column of) a key, and it accepts values typed by hand.
--    phone is a natural candidate key, so it gets a UNIQUE constraint.
CREATE TABLE advisors (
    advisor_id   INTEGER AUTO_INCREMENT,
    advisor_name VARCHAR(50) NOT NULL,
    phone        VARCHAR(20) NOT NULL,
    CONSTRAINT pk_advisors PRIMARY KEY (advisor_id),
    CONSTRAINT uq_advisors_phone UNIQUE (phone)
);

-- courses: a NATURAL key. The course code is printed in the catalogue, is stable and
-- short, so it can be the primary key itself. CHECK keeps credits in a sane range.
CREATE TABLE courses (
    course_code  VARCHAR(10) NOT NULL,
    course_title VARCHAR(50) NOT NULL,
    credits      INTEGER     NOT NULL,
    CONSTRAINT pk_courses PRIMARY KEY (course_code),
    CONSTRAINT ck_courses_credits CHECK (credits BETWEEN 1 AND 10)
);

-- students: ON DELETE SET NULL, because a student must survive the advisor leaving;
-- the column is therefore nullable.
CREATE TABLE students (
    student_id   INTEGER     NOT NULL,
    student_name VARCHAR(50) NOT NULL,
    advisor_id   INTEGER,
    CONSTRAINT pk_students PRIMARY KEY (student_id),
    CONSTRAINT fk_students_advisor FOREIGN KEY (advisor_id)
        REFERENCES advisors (advisor_id) ON DELETE SET NULL
);

-- enrolments: the JUNCTION table of the many-to-many relationship student <-> course.
-- Its primary key is the pair, so a student cannot enrol twice in one course.
-- Deleting a student deletes their enrolments (CASCADE); deleting a course that still
-- has enrolments is refused (the default, NO ACTION).
CREATE TABLE enrolments (
    student_id  INTEGER     NOT NULL,
    course_code VARCHAR(10) NOT NULL,
    grade       CHAR(1),
    status      VARCHAR(10) DEFAULT 'active' NOT NULL,
    enrolled_on DATE        DEFAULT (CURRENT_DATE) NOT NULL,  -- an expression default needs ( ) (8.0.13+)
    CONSTRAINT pk_enrolments PRIMARY KEY (student_id, course_code),
    CONSTRAINT fk_enrolments_student FOREIGN KEY (student_id)
        REFERENCES students (student_id) ON DELETE CASCADE,
    CONSTRAINT fk_enrolments_course FOREIGN KEY (course_code)
        REFERENCES courses (course_code),
    CONSTRAINT ck_enrolments_grade CHECK (grade IN ('A', 'B', 'C', 'D', 'F'))
);

-- 5. Move the data. Parents first (advisors, courses), then children. The surrogate key
--    is generated, so students find their advisor_id by joining on the natural columns.
INSERT INTO advisors (advisor_name, phone)
SELECT DISTINCT advisor_name, advisor_phone FROM enrolment_sheet;

INSERT INTO courses (course_code, course_title, credits)
SELECT DISTINCT course_code, course_title, credits FROM enrolment_sheet;

INSERT INTO students (student_id, student_name, advisor_id)
SELECT DISTINCT s.student_id, s.student_name, a.advisor_id
FROM enrolment_sheet s JOIN advisors a ON a.phone = s.advisor_phone;

INSERT INTO enrolments (student_id, course_code, grade)
SELECT student_id, course_code, grade FROM enrolment_sheet;

-- check: normalized_row_counts
SELECT 'advisors' AS table_name, COUNT(*) AS row_count FROM advisors
UNION ALL SELECT 'courses',    COUNT(*) FROM courses
UNION ALL SELECT 'enrolments', COUNT(*) FROM enrolments
UNION ALL SELECT 'students',   COUNT(*) FROM students
ORDER BY table_name;

-- 6. The split is lossless: joining the tables back gives the original sheet. Renaming a
--    course is now ONE row, and every enrolment sees the new title.
UPDATE courses SET course_title = 'Database Systems' WHERE course_code = 'DB101';

-- check: rebuilt_sheet
SELECT s.student_id, s.student_name, a.advisor_name, c.course_code, c.course_title,
       c.credits, e.grade
FROM enrolments e
JOIN students s ON s.student_id = e.student_id
JOIN courses c ON c.course_code = e.course_code
LEFT JOIN advisors a ON a.advisor_id = s.advisor_id
ORDER BY s.student_id, c.course_code;

-- 7. DEFAULT fills a column the INSERT leaves out (status and enrolled_on here).
INSERT INTO enrolments (student_id, course_code) VALUES (1004, 'DB101');

-- check: defaults_applied
SELECT student_id, course_code, status,
       CASE WHEN enrolled_on IS NOT NULL THEN 'filled' END AS enrolled_on
FROM enrolments
WHERE student_id = 1004
ORDER BY course_code;

-- 8. Every constraint, broken on purpose. Each statement fails and changes nothing.
-- PRIMARY KEY: the same student in the same course twice.
-- expect-error
INSERT INTO enrolments (student_id, course_code) VALUES (1001, 'DB101');

-- NOT NULL: a course without a title.
-- expect-error
INSERT INTO courses (course_code, course_title, credits) VALUES ('ART100', NULL, 2);

-- UNIQUE: a second advisor with the same phone number.
-- expect-error
INSERT INTO advisors (advisor_name, phone) VALUES ('Dr Smith', '555-0101');

-- A CHECK constraint: 12 credits is outside 1..10; 'E' is not a grade. (MySQL parsed and silently
-- ignored CHECK before 8.0.16; 8.0.16 and later enforce it.)
-- expect-error
INSERT INTO courses (course_code, course_title, credits) VALUES ('ART100', 'Art', 12);
-- expect-error
UPDATE enrolments SET grade = 'E' WHERE student_id = 1001 AND course_code = 'DB101';

-- FOREIGN KEY: an enrolment in a course that does not exist.
-- expect-error
INSERT INTO enrolments (student_id, course_code) VALUES (1001, 'NOPE999');

-- FOREIGN KEY, NO ACTION: a course that still has enrolments cannot be deleted.
-- expect-error
DELETE FROM courses WHERE course_code = 'DB101';

-- AUTO_INCREMENT is like GENERATED BY DEFAULT: a value typed by hand is ACCEPTED (no
-- error here, unlike PostgreSQL/Oracle GENERATED ALWAYS and SQL Server IDENTITY) and the
-- counter jumps past it. Undo it so the counts below match the other databases.
INSERT INTO advisors (advisor_id, advisor_name, phone) VALUES (99, 'Dr Smith', '555-0199');
DELETE FROM advisors WHERE advisor_id = 99;

-- check: nothing_changed
SELECT (SELECT COUNT(*) FROM advisors) AS advisors, (SELECT COUNT(*) FROM courses) AS courses,
       (SELECT COUNT(*) FROM enrolments) AS enrolments;

-- 9. ON DELETE CASCADE: deleting student 1004 deletes their two enrolments too.
DELETE FROM students WHERE student_id = 1004;

-- check: after_cascade
SELECT student_id, COUNT(*) AS enrolments
FROM enrolments
GROUP BY student_id
ORDER BY student_id;

-- 10. ON DELETE SET NULL: Dr Okafor leaves; Chen stays, without an advisor.
DELETE FROM advisors WHERE advisor_name = 'Dr Okafor';

-- check: after_set_null
SELECT s.student_id, s.student_name, a.advisor_name
FROM students s LEFT JOIN advisors a ON a.advisor_id = s.advisor_id
ORDER BY s.student_id;

-- 11. Many-to-many both ways through the junction table.
-- check: courses_per_student
SELECT s.student_name, COUNT(e.course_code) AS courses, SUM(c.credits) AS credits
FROM students s
LEFT JOIN enrolments e ON e.student_id = s.student_id
LEFT JOIN courses c ON c.course_code = e.course_code
GROUP BY s.student_id, s.student_name
ORDER BY s.student_id;

-- check: students_per_course
SELECT c.course_code, COUNT(e.student_id) AS students
FROM courses c LEFT JOIN enrolments e ON e.course_code = c.course_code
GROUP BY c.course_code
ORDER BY c.course_code;

-- 12. Read the constraints back from the catalog (information_schema; NOT NULL is a column
--     property in MySQL, not a constraint, so it is not listed). Every MySQL primary key is
--     named PRIMARY whatever name you gave it, so names are compared without the PKs.
-- check: constraint_summary
SELECT table_name, constraint_type, COUNT(*) AS how_many
FROM information_schema.table_constraints
WHERE table_schema = DATABASE()
  AND table_name IN ('advisors', 'courses', 'students', 'enrolments')
GROUP BY table_name, constraint_type
ORDER BY table_name, constraint_type;

-- The names you chose (named constraints make error messages and migrations readable).
-- check: named_constraints
SELECT table_name, constraint_name, constraint_type
FROM information_schema.table_constraints
WHERE table_schema = DATABASE()
  AND table_name IN ('advisors', 'courses', 'students', 'enrolments')
  AND constraint_type <> 'PRIMARY KEY'
ORDER BY table_name, constraint_name;

-- What each foreign key does when its parent row is deleted.
-- check: foreign_key_rules
-- (MySQL's referential_constraints names the parent table directly.)
SELECT table_name, constraint_name, referenced_table_name AS parent_table, delete_rule
FROM information_schema.referential_constraints
WHERE constraint_schema = DATABASE()
  AND table_name IN ('students', 'enrolments')
ORDER BY table_name, constraint_name;

-- Which columns accept NULL.
-- check: nullable_columns
SELECT table_name, column_name, is_nullable
FROM information_schema.columns
WHERE table_schema = DATABASE()
  AND table_name IN ('students', 'enrolments')
ORDER BY table_name, column_name;
