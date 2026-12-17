# Java 21 tutorial: the same four targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Each target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*.txt
# from the current demos (review the diff before committing).
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run clean

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Run one demo, e.g. `make run DEMO=com.tutorials.java21.virtualthreads.VirtualThreadsExample`.
# JAVA follows JAVA_HOME when it is set, so `make run` uses the same JDK as the build.
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
DEMO ?= com.tutorials.java21.virtualthreads.VirtualThreadsExample
run:
	$(MVN) -q compile
	$(JAVA) --enable-preview --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp target/classes $(DEMO)

clean:
	$(MVN) -q clean
