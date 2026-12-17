-- MySQL schema for the book catalogue (profile "mysql").
-- Author: Animesh Kumar Dubey
--
-- Idempotent: Boot runs it on every start (spring.sql.init.mode=always), and IF NOT EXISTS keeps
-- the existing rows. In MySQL a database is the namespace (SCHEMA is a synonym).
CREATE DATABASE IF NOT EXISTS t_springboot4;

-- AUTO_INCREMENT is MySQL's identity column; InnoDB is the default engine and the one with
-- transactions and foreign keys. VARCHAR needs a length in MySQL.
CREATE TABLE IF NOT EXISTS t_springboot4.books (
    id             BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    isbn           VARCHAR(13)  NOT NULL UNIQUE,
    title          VARCHAR(255) NOT NULL,
    subtitle       VARCHAR(255),
    author         VARCHAR(255) NOT NULL,
    published_year INT          NOT NULL,
    -- @Enumerated(EnumType.STRING): the enum's name; the CHECK keeps out anything else (MySQL 8.0.16+).
    genre          VARCHAR(16)  NOT NULL CHECK (genre IN ('FICTION', 'SOFTWARE', 'HISTORY'))
) ENGINE = InnoDB;
