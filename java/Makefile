# Java 8 to 26 tutorials: run one version or all of them.
# Author: Animesh Kumar Dubey
#
# Every java-<N> folder must run on its own JDK (the number in its .java-version), because
# javac's release flag and the preview features are tied to that exact version.
#
#   make test-17          java-17 with the current JAVA_HOME
#   make test             every version; each one uses JAVA_HOME_<N>_X64 or JAVA_HOME_<N>
#                         when set (actions/setup-java exports the first form), otherwise
#                         the current JAVA_HOME
#   make test-unit / test-integration / test-regression   the same loop, one suite
#   make run-all-21       every example main of java-21 with the current JAVA_HOME
#   make run-all          every example main of every version, same JDK choice as `make test`;
#                         stops at the first failure
#   make list             the version folders, oldest first

# java-8 ... java-26, sorted numerically (a plain sort would put java-10 before java-8).
VERSIONS := $(shell ls -d java-* | sed 's/java-//' | sort -n)

.PHONY: test test-unit test-integration test-regression run-all list $(addprefix test-,$(VERSIONS)) \
        $(addprefix run-all-,$(VERSIONS))

test test-unit test-integration test-regression run-all:
	@set -e; for v in $(VERSIONS); do \
	  jh=$$(printenv JAVA_HOME_$${v}_X64 || printenv JAVA_HOME_$${v} || echo "$$JAVA_HOME"); \
	  echo "==> java-$$v ($${jh:-default JDK}): make $@"; \
	  JAVA_HOME="$$jh" $(MAKE) --no-print-directory -C java-$$v $@; \
	done

# One version, whole suite, current JAVA_HOME: make test-21
$(addprefix test-,$(VERSIONS)):
	$(MAKE) --no-print-directory -C java-$(patsubst test-%,%,$@) test

# One version, every example main, current JAVA_HOME: make run-all-21
$(addprefix run-all-,$(VERSIONS)):
	$(MAKE) --no-print-directory -C java-$(patsubst run-all-%,%,$@) run-all

list:
	@for v in $(VERSIONS); do echo java-$$v; done
