# Model Context Protocol in Java (ai/mcp/java): runs the same target in both Maven projects.
# Author: Animesh Kumar Dubey
PROJECTS := mcp-sdk spring-ai-mcp

.PHONY: test test-unit test-integration test-regression golden run-all clean coverage

test test-unit test-integration test-regression golden run-all clean coverage:
	@set -e; for p in $(PROJECTS); do echo "==> $$p: make $@"; $(MAKE) -C $$p $@; done
