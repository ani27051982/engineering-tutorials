# Java 17 tutorial: the same four targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-17 make test`).
# Each target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*.txt
# from the current demos (review the diff before committing).
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run run-all list-mains clean

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# ---------------------------------------------------------------------------------------------
# Run the examples. Every example class has a main() that prints its deterministic demo.
#
#   make run DEMO=com.tutorials.java17.sealedclasses.SealedClassesExample   one example
#   make run-all      every class under src/main/java with a static main, stops at the first failure
#   make list-mains   the classes run-all runs
#
# JAVA follows JAVA_HOME when it is set, so the examples run on the same JDK as the build.
# JAVA_FLAGS: the surefire argLine from pom.xml, so a demo runs exactly as the regression test
# runs it.
#   --enable-preview loads the classes compiled with preview features (only on JDK 17).
# Override either on the command line, for example `make run-all JAVA_FLAGS=`.
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
JAVA_FLAGS := --enable-preview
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

# Per-class extras, used by run and run-all: RUN_FLAGS.<class> (JVM options) and RUN_CP.<class>
# (appended to the class path, starting with ':').
# FilterFactoryMain is the child-JVM entry point of the deserialization-filter example: it shows
# the JVM-wide filter factory only when one is configured, so it gets the same system property
# as JvmFlagsIntegrationTest.
RUN_FLAGS.com.tutorials.java17.deserializationfilters.FilterFactoryMain := \
  -Djdk.serialFilterFactory=com.tutorials.java17.deserializationfilters.RejectDateFilterFactory

# $(call java_cmd,package.Class): the java command line for one example.
java_cmd = $(JAVA) $(JAVA_FLAGS) $(RUN_FLAGS.$(1)) -cp target/classes$(RUN_CP.$(1)) $(1)

run:
	@if [ -z "$(DEMO)" ]; then \
	  echo "usage: make run DEMO=com.tutorials.java17.<package>.<Class>   (make list-mains lists them)" >&2; \
	  exit 2; fi
	$(MVN) -q compile
	$(call java_cmd,$(DEMO))

run-all:
	$(MVN) -q compile
	@set -e; $(foreach c,$(RUN_ALL),echo "==> $(c)"; \
	  $(call java_cmd,$(c)) || { echo "run-all: $(c) failed" >&2; exit 1; }; ) \
	echo "run-all: $(words $(RUN_ALL)) examples ran"

list-mains:
	@for c in $(RUN_ALL); do echo "$$c"; done
	@for c in $(RUN_ALL_SKIP); do echo "$$c   (skipped by run-all, see README.md)"; done

clean:
	$(MVN) -q clean
