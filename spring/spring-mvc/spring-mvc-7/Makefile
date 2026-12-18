# Spring MVC 7 tutorial: the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (Java 21), for example
#   JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make test
# Each test target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*
# from the current responses (review the diff before committing).
#
# Databases: `make test` needs none (the in-memory store and H2 are the defaults). The
# "database" tests run against a real server picked with DB, started from the repo root with
#   docker compose -f databases/docker-compose.yml up -d --wait postgresql
#   make test-db DB=postgresql        # or mysql, oracle, sqlserver, h2
MVN ?= mvn -B --no-transfer-progress
DB ?=
MAIN ?= com.tutorials.springmvc7.database.RepositoryDemo
DATABASES := h2 postgresql mysql oracle sqlserver

.PHONY: test test-unit test-integration test-regression test-db golden run run-main clean coverage

# All three suites, one after the other.
test: test-unit test-integration test-regression

# Plain classes and controllers in isolation (Mockito, standalone MockMvc).
test-unit:
	$(MVN) test -Dgroups=unit

# The real Spring context: embedded Tomcat on a random port + full MockMvc context.
test-integration:
	$(MVN) test -Dgroups=integration

# Golden responses and named tests that pin easy-to-break behaviour.
test-regression:
	$(MVN) test -Dgroups=regression

# The JDBC and JPA repositories, the demos and the HTTP API on the database named by DB.
test-db:
	@case " $(DATABASES) " in *" $(DB) "*) ;; \
	  *) echo "usage: make test-db DB=<one of: $(DATABASES)>" >&2; exit 2;; esac
	DB=$(DB) $(MVN) test -Dgroups=database

# Rewrite the golden files from the current behaviour.
golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Start the catalogue on http://localhost:8080 (Ctrl+C to stop).
run:
	$(MVN) test-compile exec:exec

# Run one example's main, for example
#   make run-main MAIN=com.tutorials.springmvc7.database.jdbc.JdbcBookRepository DB=postgresql
# The default MAIN runs the in-memory, JDBC and JPA demos one after the other.
run-main:
	DB=$(DB) $(MVN) -q test-compile exec:exec@main -Dmain=$(MAIN)

clean:
	$(MVN) -q clean

# Line coverage: the JaCoCo agent records every test target above into target/jacoco.exec (they
# add up); this writes target/site/jacoco/ (index.html, jacoco.xml). CI gates jacoco.xml at 90%.
#   make test coverage
coverage:
	$(MVN) -q jacoco:report
