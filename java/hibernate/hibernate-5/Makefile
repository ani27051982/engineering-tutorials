# Hibernate ORM 5 tutorial: the four standard targets, plus the real-database ones.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-11 make test`).
# Each test target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*.txt from
# the current demos (review the diff before committing).
#
# H2 in memory is the default database. DB=postgresql|mysql|oracle|sqlserver switches every target
# that talks to a database (it becomes the system property `db`); start one with
#   docker compose -f ../../../databases/docker-compose.yml up -d --wait postgresql
MVN ?= mvn -B --no-transfer-progress
DB ?=
DB_FLAG = $(if $(DB),-Ddb=$(DB),)

.PHONY: test test-unit test-integration test-regression test-db golden run run-all list-mains clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit $(DB_FLAG)

# Includes the "database" tests, which skip themselves unless DB names a real database.
test-integration:
	$(MVN) test -Dgroups=integration $(DB_FLAG)

# Golden files hold the H2 output, so the golden comparison skips itself on other databases.
test-regression:
	$(MVN) test -Dgroups=regression $(DB_FLAG)

# Every lesson against one real database: make test-db DB=postgresql
test-db:
	@if [ -z "$(DB)" ]; then echo "usage: make test-db DB=postgresql|mysql|oracle|sqlserver" >&2; exit 2; fi
	$(MVN) test -Dgroups=database -Ddb=$(DB)

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# ---------------------------------------------------------------------------------------------
# Run the lessons. Every lesson class has a main() that prints its deterministic demo.
#
#   make run DEMO=com.tutorials.hibernate5.fetching.FetchingLesson            one lesson on H2
#   make run DEMO=com.tutorials.hibernate5.fetching.FetchingLesson DB=mysql   the same on MySQL
#   make run-all      every class under src/main/java with a static main, stops at the first failure
#   make list-mains   the classes run-all runs
#
# JAVA follows JAVA_HOME when it is set, so the lessons run on the same JDK as the build.
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
JAVA_FLAGS :=
DEMO ?=
CLASSPATH_FILE := target/classpath.txt

MAIN_PATTERN := ^[[:space:]]*public static void main[(]String
MAINS = $(shell for f in $$(grep -rlE '$(MAIN_PATTERN)' --include='*.java' src/main/java); do \
          echo "$$(sed -n 's/^package \([A-Za-z0-9_.]*\);.*/\1/p' $$f).$$(basename $$f .java)"; done | sort)

# Classes run-all leaves out (each needs a manual command, given in README.md). None here.
RUN_ALL_SKIP :=
RUN_ALL = $(filter-out $(RUN_ALL_SKIP),$(MAINS))

# $(call java_cmd,package.Class): the java command line for one lesson (dependencies from Maven).
java_cmd = $(JAVA) $(JAVA_FLAGS) $(DB_FLAG) -cp target/classes:$$(cat $(CLASSPATH_FILE)) $(1)

$(CLASSPATH_FILE): pom.xml
	$(MVN) -q dependency:build-classpath -Dmdep.includeScope=runtime -Dmdep.outputFile=$(CLASSPATH_FILE)

run:
	@if [ -z "$(DEMO)" ]; then \
	  echo "usage: make run DEMO=com.tutorials.hibernate5.<package>.<Class> [DB=...]   (make list-mains lists them)" >&2; \
	  exit 2; fi
	$(MVN) -q compile
	@$(MAKE) --no-print-directory $(CLASSPATH_FILE)
	$(call java_cmd,$(DEMO))

run-all:
	$(MVN) -q compile
	@$(MAKE) --no-print-directory $(CLASSPATH_FILE)
	@set -e; $(foreach c,$(RUN_ALL),echo "==> $(c)"; \
	  $(call java_cmd,$(c)) || { echo "run-all: $(c) failed" >&2; exit 1; }; ) \
	echo "run-all: $(words $(RUN_ALL)) lessons ran"

list-mains:
	@for c in $(RUN_ALL); do echo "$$c"; done
	@for c in $(RUN_ALL_SKIP); do echo "$$c   (skipped by run-all, see README.md)"; done

clean:
	$(MVN) -q clean

# Line coverage: the JaCoCo agent records every test target above into target/jacoco.exec (they
# add up); this writes target/site/jacoco/ (index.html, jacoco.xml). CI gates jacoco.xml at 90%.
#   make test coverage
coverage:
	$(MVN) -q jacoco:report
