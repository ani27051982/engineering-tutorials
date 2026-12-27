-- SQL Server schema for the book catalogue (profile "sqlserver").
-- Author: Animesh Kumar Dubey
--
-- Idempotent: Boot runs it on every start. T-SQL has no CREATE ... IF NOT EXISTS, so each
-- statement checks first. The script runs on its own connection (in master); the table name is
-- written database.schema.table because the database may have been created a moment ago.
-- (Boot splits the script on ";": keep each statement free of inner semicolons.)
-- The UTF-8 collation (SQL Server 2019+) matters: under the server's default collation VARCHAR has a
-- one-byte code page, and every character outside it is silently stored as '?'.
IF DB_ID('t_springboot4') IS NULL CREATE DATABASE t_springboot4 COLLATE Latin1_General_100_CI_AS_SC_UTF8;

-- IDENTITY(1,1) is SQL Server's identity column: start at 1, step 1. The length of a VARCHAR counts
-- bytes, not characters: 765 holds 255 Java chars of up to 3 bytes each.
IF OBJECT_ID('t_springboot4.dbo.books', 'U') IS NULL
CREATE TABLE t_springboot4.dbo.books (
    id             BIGINT IDENTITY(1, 1) PRIMARY KEY,
    isbn           VARCHAR(13)  NOT NULL UNIQUE,
    title          VARCHAR(765) NOT NULL,
    subtitle       VARCHAR(765),
    author         VARCHAR(765) NOT NULL,
    published_year INT          NOT NULL,
    -- @Enumerated(EnumType.STRING): the enum's name; the CHECK keeps out anything else.
    genre          VARCHAR(16)  NOT NULL CHECK (genre IN ('FICTION', 'SOFTWARE', 'HISTORY'))
);
