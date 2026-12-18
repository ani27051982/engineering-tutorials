# connect/java: MongoDB and Redis from plain Java, the same four test targets as every folder.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Each test target runs one JUnit 5 tag. DBS (comma-separated, default all six) picks the
# databases: an integration or regression test for a database not in DBS is skipped, not failed,
# so `make test DBS=redis` needs only the Redis container. Unit tests need no database at all.
# `make golden` rewrites ../../tests/regression/golden/connect-java-*.txt from the current demos
# (review the diff before committing).
# `make coverage DB=mongodb` (or redis) writes target/site/jacoco/jacoco.xml for that lesson's
# package from the coverage the three test targets recorded (CI gates it at 90%).
MVN ?= mvn -B --no-transfer-progress
DBS ?= postgresql,mysql,oracle,sqlserver,mongodb,redis
export DBS

.PHONY: test test-unit test-integration test-regression golden run run-all list-mains clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true -Dtest='GoldenOutputTest#*Unchanged'

# ---------------------------------------------------------------------------------------------
# Run the examples. Every example class has a main() that prints its deterministic demo.
#
#   make run DEMO=com.tutorials.connect.redis.RedisExample   one example
#   make run-all      every class with a static main, stops at the first failure
#   make list-mains   the classes run-all runs
#
# Unlike a JDK-only tutorial, these classes need the drivers on the class path: Maven writes
# that class path to target/classpath.txt (dependency:build-classpath) and java reads it back.
# JAVA follows JAVA_HOME when it is set, so the examples run on the same JDK as the build.
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
DEMO ?=

MAIN_PATTERN := ^[[:space:]]*public static void main[(]String
MAINS = $(shell for f in $$(grep -rlE '$(MAIN_PATTERN)' --include='*.java' src/main/java); do \
          echo "$$(sed -n 's/^package \([A-Za-z0-9_.]*\);.*/\1/p' $$f).$$(basename $$f .java)"; done | sort)

# $(call java_cmd,package.Class): the java command line for one example.
java_cmd = $(JAVA) -cp target/classes:$$(cat target/classpath.txt) $(1)

target/classpath.txt: pom.xml
	$(MVN) -q dependency:build-classpath -Dmdep.outputFile=target/classpath.txt -Dmdep.includeScope=runtime

run: target/classpath.txt
	@if [ -z "$(DEMO)" ]; then \
	  echo "usage: make run DEMO=com.tutorials.connect.<db>.<Class>   (make list-mains lists them)" >&2; \
	  exit 2; fi
	$(MVN) -q compile
	$(call java_cmd,$(DEMO))

run-all: target/classpath.txt
	$(MVN) -q compile
	@set -e; $(foreach c,$(MAINS),echo "==> $(c)"; \
	  $(call java_cmd,$(c)) || { echo "run-all: $(c) failed" >&2; exit 1; }; ) \
	echo "run-all: $(words $(MAINS)) examples ran"

list-mains:
	@for c in $(MAINS); do echo "$$c"; done

clean:
	$(MVN) -q clean

coverage:
	@case "$(DB)" in mongodb|redis) ;; *) echo "usage: make coverage DB=mongodb|redis" >&2; exit 2;; esac
	$(MVN) -q jacoco:report -Dcoverage.include='com/tutorials/connect/$(DB)/*'
