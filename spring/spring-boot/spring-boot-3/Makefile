# Spring Boot 3.5 tutorial: the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (Java 21), for example
#   JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make test
# Each test target runs one JUnit 5 tag (-Dgroups=<tag>), so the three suites can be run alone.
# `make golden` rewrites tests/regression/golden/*.json from the running app (review the diff!).
# `make run` starts the demo app on http://localhost:8080 with the "demo" profile.
#
# Real databases (opt-in; H2 stays the default for every target above):
#   make test-db DB=postgresql     the "database"-tagged tests with the postgresql profile
#                                  (DB = postgresql | mysql | oracle | sqlserver)
#   make demo-db [DB=oracle]       run databases.DatabaseDemo (JPA, JdbcClient, JdbcTemplate) and exit
#   make run-db DB=mysql           the web app with the demo and mysql profiles
# Start a server with: docker compose -f ../../../databases/docker-compose.yml up -d --wait <DB>
MVN ?= mvn -B --no-transfer-progress
DB ?=
DATABASES := postgresql mysql oracle sqlserver

.PHONY: test test-unit test-integration test-regression golden run clean test-db demo-db run-db check-db coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

run:
	$(MVN) spring-boot:run -Dspring-boot.run.profiles=demo

check-db:
	@case " $(DATABASES) " in *" $(DB) "*) ;; *) echo "DB must be one of: $(DATABASES) (got '$(DB)')"; exit 2;; esac

# -Ddb=... is read by tests/support/DatabaseProfiles (the profile) and enables the tagged classes.
test-db: check-db
	$(MVN) test -Dgroups=database -Ddb=$(DB)

# start-class, not spring-boot.run.main-class: the starter parent already sets the plugin's
# mainClass to ${start-class}, and an explicit plugin setting beats a -D user property.
demo-db:
	$(MVN) compile spring-boot:run -Dstart-class=com.tutorials.springboot3.databases.DatabaseDemo $(if $(DB),-Dspring-boot.run.arguments=$(DB))

run-db: check-db
	$(MVN) spring-boot:run -Dspring-boot.run.profiles=demo,$(DB)

clean:
	$(MVN) -q clean

# Line coverage: the JaCoCo agent records every test target above into target/jacoco.exec (they
# add up); this writes target/site/jacoco/ (index.html, jacoco.xml). CI gates jacoco.xml at 90%.
#   make test coverage
coverage:
	$(MVN) -q jacoco:report
