-- SQL Server schema for the book catalogue (profile "sqlserver").
-- Author: Animesh Kumar Dubey
--
-- Idempotent: Boot runs it on every start. T-SQL has no CREATE ... IF NOT EXISTS, so each
-- statement checks first. The script runs on its own connection (in master); the table name is
-- written database.schema.table because the database may have been created a moment ago.
-- (Boot splits the script on ";": keep each statement free of inner semicolons.)
IF DB_ID('t_springboot2') IS NULL CREATE DATABASE t_springboot2;

-- IDENTITY(1,1) is SQL Server's identity column: start at 1, step 1.
IF OBJECT_ID('t_springboot2.dbo.books', 'U') IS NULL
CREATE TABLE t_springboot2.dbo.books (
    id             BIGINT IDENTITY(1, 1) PRIMARY KEY,
    isbn           VARCHAR(13)  NOT NULL UNIQUE,
    title          VARCHAR(255) NOT NULL,
    author         VARCHAR(255) NOT NULL,
    published_year INT          NOT NULL,
    copies         INT          NOT NULL
);
