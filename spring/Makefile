# Spring MVC, Spring Boot and Spring AI tutorials: run one folder or all of them.
# Author: Animesh Kumar Dubey
#
# Each folder pins its Java major in .java-version (spring-mvc-5: 8, spring-boot-2: 11,
# spring-mvc-6: 17, the rest: 21). `make test` gives each folder JAVA_HOME_<N>_X64 or
# JAVA_HOME_<N> when set, otherwise the current JAVA_HOME.
#
#   make test             every folder, all three suites
#   make test-unit / test-integration / test-regression
#   make list

PROJECTS := $(sort $(wildcard spring-mvc/spring-mvc-* spring-boot/spring-boot-* spring-ai/spring-ai-*))

.PHONY: test test-unit test-integration test-regression list

test test-unit test-integration test-regression:
	@set -e; for p in $(PROJECTS); do \
	  v=$$(cat $$p/.java-version); \
	  jh=$$(printenv JAVA_HOME_$${v}_X64 || printenv JAVA_HOME_$${v} || echo "$$JAVA_HOME"); \
	  echo "==> $$p (Java $$v): make $@"; \
	  JAVA_HOME="$$jh" $(MAKE) --no-print-directory -C $$p $@; \
	done

list:
	@for p in $(PROJECTS); do echo $$p; done
