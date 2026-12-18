# LangChain4j tutorial (ai/langchain4j): the same targets as every other folder.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Every test runs offline against deterministic stand-in models: no API key, no network
# (Maven Central is only needed the first time, to download dependencies).
# Each test target runs one JUnit Jupiter tag. The Postgres integration tests read PGVECTOR_URL
# (for example postgresql://postgres:postgres@localhost:5432/ai) and skip only when it is unset.
# `make golden` rewrites tests/regression/golden/* from the current behaviour (review the diff).
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
CLASSPATH_FILE := target/classpath.txt
PACKAGE := com.tutorials.langchain4j

# One entry point per lesson, in lesson order.
LESSONS := \
	lesson01_chatstreaming.ChatAndStreamingDemo \
	lesson02_aiservices.AiServicesDemo \
	lesson03_structuredoutput.StructuredOutputDemo \
	lesson04_tools.ToolsDemo \
	lesson05_chatmemory.ChatMemoryDemo \
	lesson06_rag.RagDemo \
	lesson07_advancedrag.AdvancedRagDemo \
	lesson08_agentsmcp.AgentsAndMcpDemo \
	lesson09_guardrails.GuardrailsDemo

.PHONY: test test-unit test-integration test-regression golden run-all clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Compiles once, then runs every lesson's main with plain `java`. target/test-classes is on the
# classpath because lesson 08 starts the MCP server that lives in the test sources.
run-all:
	$(MVN) -q test-compile dependency:build-classpath -Dmdep.outputFile=$(CLASSPATH_FILE)
	@for lesson in $(LESSONS); do \
		$(JAVA) -cp "target/classes:target/test-classes:$$(cat $(CLASSPATH_FILE))" $(PACKAGE).$$lesson || exit 1; \
		echo; \
	done

clean:
	$(MVN) -q clean

# Line coverage of src/main (JaCoCo) over every test tag in one run: target/site/jacoco/jacoco.xml.
# CI fails the build below 90%.
coverage:
	$(MVN) test jacoco:report
