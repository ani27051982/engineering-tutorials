# Spring Boot 4.2 tutorial: the same targets as every other folder in the repo.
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
# Maven in batch mode without download progress; override with MVN=... if needed.
MVN ?= mvn -B --no-transfer-progress
DB ?=
DATABASES := postgresql mysql oracle sqlserver

.PHONY: test test-unit test-integration test-regression golden run clean test-db demo-db run-db check-db coverage

# All three suites, each in its own Maven run.
test: test-unit test-integration test-regression

# Fast tests without a Spring context (or with one controller only).
test-unit:
	$(MVN) test -Dgroups=unit

# Boot contexts: full app on a random port, @WebMvcTest and @DataJpaTest slices.
test-integration:
	$(MVN) test -Dgroups=integration

# Golden files and behaviour pins.
test-regression:
	$(MVN) test -Dgroups=regression

# Rewrite the golden files from the current behaviour.
golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Start the app with the demo profile (fake pricing endpoint enabled).
run:
	$(MVN) spring-boot:run -Dspring-boot.run.profiles=demo

# Fails fast with a readable message when DB is missing or unknown.
check-db:
	@case " $(DATABASES) " in *" $(DB) "*) ;; *) echo "DB must be one of: $(DATABASES) (got '$(DB)')"; exit 2;; esac

# The "database"-tagged tests; -Ddb=... picks the profile (tests/support/DatabaseProfiles).
test-db: check-db
	$(MVN) test -Dgroups=database -Ddb=$(DB)

# The JPA / JdbcClient / JdbcTemplate demo. start-class, not spring-boot.run.main-class: the starter
# parent already sets the plugin's mainClass to ${start-class}, and that beats a -D user property.
demo-db:
	$(MVN) compile spring-boot:run -Dstart-class=com.tutorials.springboot4.databases.DatabaseDemo $(if $(DB),-Dspring-boot.run.arguments=$(DB))

# The web app on a real database.
run-db: check-db
	$(MVN) spring-boot:run -Dspring-boot.run.profiles=demo,$(DB)

# Remove target/.
clean:
	$(MVN) -q clean

# Line coverage: the JaCoCo agent records every test target above into target/jacoco.exec (they
# add up); this writes target/site/jacoco/ (index.html, jacoco.xml). CI gates jacoco.xml at 90%.
#   make test coverage
coverage:
	$(MVN) -q jacoco:report
