# JDBC tutorial: the same four test targets as every other folder in the repo, plus test-db.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Each target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*.txt
# from the current demos on H2 (review the diff before committing).
#
# The default database is H2 in memory, so nothing needs to be running. To use a real one:
#   make test-db DB=postgresql      the tests tagged "database" against that database
#   make run-all DB=oracle          every example main against Oracle
#   make test DB=mysql              unit and regression stay on H2, integration runs on MySQL
# DB is one of h2, postgresql, mysql, oracle, sqlserver; hosts, ports and passwords come from
# PG_*, MYSQL_*, ORACLE_*, MSSQL_* environment variables (see README.md, "Databases").
MVN ?= mvn -B --no-transfer-progress
DB ?=
DB_FLAG = $(if $(DB),-Ddb=$(DB),)

.PHONY: test test-unit test-integration test-regression test-db golden run run-all list-mains classpath clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration $(DB_FLAG)

test-regression:
	$(MVN) test -Dgroups=regression

# The integration tests tagged "database", against the database in DB (required).
test-db:
	@if [ -z "$(DB)" ]; then \
	  echo "usage: make test-db DB=postgresql|mysql|oracle|sqlserver" >&2; exit 2; fi
	$(MVN) test -Dgroups=database -Ddb=$(DB)

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# ---------------------------------------------------------------------------------------------
# Run the examples. Every example class has a main() that prints its deterministic demo.
#
#   make run DEMO=com.tutorials.jdbc.statements.StatementsExample            on H2
#   make run DEMO=com.tutorials.jdbc.statements.StatementsExample DB=mysql   on MySQL
#   make run-all      every class under src/main/java with a static main, stops at the first failure
#   make list-mains   the classes run-all runs
#
# JAVA follows JAVA_HOME when it is set, so the examples run on the same JDK as the build. The
# class path is target/classes plus the runtime dependencies (drivers, HikariCP, SLF4J), which
# Maven writes to target/classpath.txt.
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
JAVA_FLAGS :=
DEMO ?=

# package.Class of every non-test source file with `public static void main(String...)`: the
# package line of the file plus the file name, sorted.
# (The pattern lives in its own variable: an unbalanced '(' inside $(shell ...) would end it early.)
MAIN_PATTERN := ^[[:space:]]*public static void main[(]String
MAINS = $(shell for f in $$(grep -rlE '$(MAIN_PATTERN)' --include='*.java' src/main/java); do \
          echo "$$(sed -n 's/^package \([A-Za-z0-9_.]*\);.*/\1/p' $$f).$$(basename $$f .java)"; done | sort)

# Classes run-all leaves out (each needs a manual command, given in README.md). None here.
RUN_ALL_SKIP :=
RUN_ALL = $(filter-out $(RUN_ALL_SKIP),$(MAINS))

# $(call java_cmd,package.Class): the java command line for one example.
java_cmd = $(JAVA) $(JAVA_FLAGS) $(DB_FLAG) -cp target/classes:$$(cat target/classpath.txt) $(1)

classpath:
	$(MVN) -q compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt -Dmdep.includeScope=runtime

run: classpath
	@if [ -z "$(DEMO)" ]; then \
	  echo "usage: make run DEMO=com.tutorials.jdbc.<package>.<Class> [DB=...]   (make list-mains lists them)" >&2; \
	  exit 2; fi
	$(call java_cmd,$(DEMO))

run-all: classpath
	@set -e; $(foreach c,$(RUN_ALL),echo "==> $(c)"; \
	  $(call java_cmd,$(c)) || { echo "run-all: $(c) failed" >&2; exit 1; }; ) \
	echo "run-all: $(words $(RUN_ALL)) examples ran"

list-mains:
	@for c in $(RUN_ALL); do echo "$$c"; done
	@for c in $(RUN_ALL_SKIP); do echo "$$c   (skipped by run-all, see README.md)"; done

clean:
	$(MVN) -q clean

# Line coverage: the JaCoCo agent records every test target above into target/jacoco.exec (they
# add up); this writes target/site/jacoco/ (index.html, jacoco.xml). Each database's own code paths
# run only in `make test-db`, so CI adds the H2 run and the four database runs together and gates
# that figure at 90%. Locally: make test, then make test-db DB=... for each database, then
#   make coverage
coverage:
	$(MVN) -q jacoco:report
