# MCP with Spring AI (ai/mcp/java/spring-ai-mcp): the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Every test runs offline against the stand-in ChatModel: no API key, no network (Maven Central is
# only needed the first time). The MCP server listens on 127.0.0.1 only.
# Each target runs one JUnit Jupiter tag; `make golden` rewrites tests/regression/golden/* from the
# current behaviour (review the diff before committing).
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run run-all list-mains classpath clean coverage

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
#   make run        the MCP server on http://127.0.0.1:8080/mcp until Ctrl+C
#   make run-all    every *Demo main (server + client on a free port, prints a transcript)
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
MAINS = $(shell find src/main/java -name '*Demo.java' | sort | sed -e 's|src/main/java/||' -e 's|\.java$$||' -e 's|/|.|g')

classpath:
	$(MVN) -q compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt

java_cmd = $(JAVA) -cp target/classes:$$(cat target/classpath.txt) $(1)

run: classpath
	$(call java_cmd,com.tutorials.springmcp.server.CatalogueServerApplication)

run-all: classpath
	@set -e; $(foreach c,$(MAINS),echo "==> $(c)"; \
	  $(call java_cmd,$(c)) || { echo "run-all: $(c) failed" >&2; exit 1; }; ) \
	echo "run-all: $(words $(MAINS)) demos ran"

list-mains:
	@for c in $(MAINS); do echo "$$c"; done

clean:
	$(MVN) -q clean

# Line coverage of src/main (JaCoCo) over every test tag in one run: target/site/jacoco/jacoco.xml.
# CI fails the build below 90%.
coverage:
	$(MVN) test jacoco:report
