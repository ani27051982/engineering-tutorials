-- PostgreSQL extensions: CREATE EXTENSION, pg_trgm fuzzy search, pgcrypto hashing
-- Author: Animesh Kumar Dubey
--
-- Run it: make run LESSON=postgresql/extensions DB=postgresql   (from databases/)
-- By hand: psql -f ../../sql/seed/postgresql.sql -f postgresql.sql in an empty schema
-- (creating these extensions needs superuser or, for trusted ones, CREATE on the database).
--
-- An extension is a package of SQL objects (types, functions, operators, index methods)
-- plus usually a shared library, installed into ONE database with CREATE EXTENSION. The
-- server must already have its files; the pgvector/pgvector image used here ships the
-- standard "contrib" set plus pgvector. Objects go into the first schema of search_path,
-- which for this lesson is its own schema, and an extension can be installed only once
-- per database.

-- 1. What the server could install, and what this database has installed. Versions vary
--    between image builds, so they are printed, not checked.
-- show: available_extensions
SELECT name, default_version, installed_version, comment
FROM pg_available_extensions
ORDER BY name;

-- A few well-known names, checked: this image has pgvector but not PostGIS or TimescaleDB,
-- which need images of their own.
-- check: present_in_this_image
SELECT n.name, EXISTS (SELECT 1 FROM pg_available_extensions a WHERE a.name = n.name) AS available
FROM (VALUES ('pg_trgm'), ('pgcrypto'), ('vector'), ('pg_stat_statements'), ('postgis'), ('timescaledb')) AS n(name)
ORDER BY n.name;

-- 2. Install two extensions. They land in the lesson's schema (first in search_path).
--    In an application you would usually write CREATE EXTENSION IF NOT EXISTS ... SCHEMA x.
CREATE EXTENSION pg_trgm;
CREATE EXTENSION pgcrypto;

-- check: installed_here
SELECT e.extname, e.extnamespace::regnamespace::text = current_schema() AS in_lesson_schema
FROM pg_extension e
WHERE e.extname IN ('pg_trgm', 'pgcrypto')
ORDER BY e.extname;

-- The objects an extension owns are tracked as dependencies (pg_depend type 'e'), which is
-- how DROP EXTENSION knows what to remove. pg_trgm brings its own operator classes:
-- check: extension_members
SELECT opc.opcname, am.amname
FROM pg_opclass opc
JOIN pg_am am ON am.oid = opc.opcmethod
JOIN pg_depend d ON d.classid = 'pg_opclass'::regclass AND d.objid = opc.oid AND d.deptype = 'e'
JOIN pg_extension e ON e.oid = d.refobjid
WHERE e.extname = 'pg_trgm'
ORDER BY opc.opcname;

-- 3. pg_trgm splits text into trigrams (three-character pieces, with padding at word
--    boundaries). similarity = shared trigrams / all distinct trigrams of both strings.
-- check: trigrams
SELECT show_trgm('desk') AS trigrams_of_desk,
       ROUND(similarity('keyboard', 'keybord')::numeric, 2)  AS typo,
       ROUND(similarity('keyboard', 'monitor')::numeric, 2)  AS unrelated;

-- 4. Fuzzy search: % is "similarity above pg_trgm.similarity_threshold (0.3)". Ordering by
--    similarity puts the best match first even when the user misspells the word.
-- check: fuzzy_product_search
SELECT product_name, ROUND(similarity(product_name, 'Mechanicl Keybord')::numeric, 2) AS score
FROM products
WHERE product_name % 'Mechanicl Keybord'
ORDER BY score DESC, product_id;

-- word_similarity compares the search term with the best-matching part of a longer text,
-- so a short query is not penalised for everything else in the name.
-- check: word_similarity
SELECT product_name,
       ROUND(similarity('headphone', product_name)::numeric, 2)      AS whole_string,
       ROUND(word_similarity('headphone', product_name)::numeric, 2) AS best_word
FROM products
WHERE 'headphone' <% product_name
ORDER BY best_word DESC, product_id;

-- 5. A trigram index. gin_trgm_ops makes LIKE / ILIKE '%term%' and regular expressions
--    indexable, which a B-tree cannot do with a leading wildcard. gist_trgm_ops also
--    supports ORDER BY product_name <-> 'term' (distance = 1 - similarity) with LIMIT.
CREATE INDEX products_name_trgm ON products USING gin (product_name gin_trgm_ops);

SET enable_seqscan = off;

-- show: plan_ilike_uses_trigram_index
EXPLAIN (COSTS OFF) SELECT product_id FROM products WHERE product_name ILIKE '%desk%';

-- show: plan_similarity_uses_trigram_index
EXPLAIN (COSTS OFF) SELECT product_id FROM products WHERE product_name % 'Standng Desk';

RESET enable_seqscan;

-- check: ilike_contains
SELECT product_id, product_name FROM products WHERE product_name ILIKE '%desk%' ORDER BY product_id;

-- 6. pgcrypto. digest() computes standard hashes; the result is bytea, encode() gives hex.
--    Deterministic: the same input always gives the same hash.
-- check: digests
SELECT encode(digest('hello', 'sha256'), 'hex') AS sha256_hello,
       encode(digest('hello', 'md5'), 'hex')    AS md5_hello,
       encode(hmac('hello', 'secret-key', 'sha256'), 'hex') AS hmac_sha256;

-- 7. gen_random_uuid() is built into PostgreSQL 13+ (pgcrypto keeps a copy for old
--    code). It returns random version 4 UUIDs: check the shape, not the value.
-- check: uuid_shape
SELECT length(u::text) AS text_length,
       substr(u::text, 15, 1) AS version_digit,
       substr(u::text, 20, 1) IN ('8', '9', 'a', 'b') AS rfc_variant,
       u <> gen_random_uuid() AS differs_each_call
FROM (SELECT gen_random_uuid() AS u) s;

-- 8. Password hashing: crypt() with a salt from gen_salt('bf') (bcrypt). The salt is random,
--    so the hash differs every time; verify by hashing the attempt with the stored hash as
--    the salt. The cost is 8 here to keep the lesson fast; use 10 or more for real
--    passwords. Never store plain digest() of a password: it is fast to brute-force.
CREATE TABLE app_users (username TEXT PRIMARY KEY, password_hash TEXT NOT NULL);
INSERT INTO app_users VALUES ('asha', crypt('correct horse', gen_salt('bf', 8)));

-- check: password_check
SELECT username,
       left(password_hash, 7)                                   AS bcrypt_prefix,
       password_hash = crypt('correct horse', password_hash)    AS right_password,
       password_hash = crypt('wrong horse', password_hash)      AS wrong_password
FROM app_users;

-- 9. Symmetric encryption with OpenPGP format: encrypt, store bytea, decrypt with the key.
--    The ciphertext is random each time; the round trip is what we can check.
-- check: pgp_round_trip
SELECT pgp_sym_decrypt(pgp_sym_encrypt('card ending 4242', 'k3y'), 'k3y') AS decrypted;

-- 10. Removing an extension removes every object it owns; dependent objects (our trigram
--     index) block the drop unless CASCADE is given.
-- expect-error
DROP EXTENSION pg_trgm;

DROP EXTENSION pg_trgm CASCADE;

-- check: after_drop
SELECT extname FROM pg_extension WHERE extname IN ('pg_trgm', 'pgcrypto') ORDER BY extname;

-- 11. Clean up. An extension can exist only once per database, so a copy left in this
--     lesson's schema would make CREATE EXTENSION pgcrypto fail in every other schema.
--     app_users only stores crypt() output as text, so nothing depends on the extension.
DROP EXTENSION pgcrypto;
