# Targets use local tools when present and Docker otherwise.
GRADLE := $(shell [ -x ./gradlew ] && echo ./gradlew || echo gradle)
# The web build generates its gRPC-Web client from ../proto, so Docker mounts the repository root.
NPM_DOCKER := docker run --rm -v "$(CURDIR)":/src -w /src/web node:24-alpine npm
GRADLE_DOCKER := docker run --rm -v "$(CURDIR)":/src -v mayday-gradle:/home/gradle/.gradle -w /src gradle:9-jdk25 gradle --no-daemon
JAVA_DOCKER := docker run --rm -it -p 8080:8080 -p 9090:9090 -v "$(CURDIR)/build/libs":/opt/mayday -e MAYDAY_DATA_DIR -e MAYDAY_DEMO -e MAYDAY_DEV_LOGIN eclipse-temurin:25-jre-alpine java
HAVE_NODE := $(shell command -v npm 2>/dev/null)
HAVE_JAVA := $(shell command -v java 2>/dev/null)
JAR := build/libs/mayday.jar

.PHONY: web build test e2e run demo stack local image up down clean site-check load

web:
ifdef HAVE_NODE
	cd web && npm ci && npm run build
else
	$(NPM_DOCKER) ci && $(NPM_DOCKER) run build
endif

build: web
ifdef HAVE_JAVA
	$(GRADLE) bootJar
else
	$(GRADLE_DOCKER) bootJar
endif

test:
ifdef HAVE_JAVA
	$(GRADLE) test
else
	docker run --rm -v "$(CURDIR)":/src -v mayday-gradle:/home/gradle/.gradle -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal --add-host=host.docker.internal:host-gateway -w /src gradle:9-jdk25 gradle --no-daemon test
endif

# Browser use-case tests (Playwright). Headless; `make e2e HEADED=1` shows the browser, SLOWMO=<ms> sets the delay per action.
e2e: web
	MAYDAY_E2E_HEADED=$(if $(filter 1 true yes,$(HEADED)),true,false) MAYDAY_E2E_SLOWMO=$(SLOWMO) $(GRADLE) e2e

run: build
ifdef HAVE_JAVA
	java -jar $(JAR)
else
	$(JAVA_DOCKER) -jar /opt/mayday/mayday.jar
endif

demo: build
ifdef HAVE_JAVA
	MAYDAY_DEMO=true MAYDAY_DEV_LOGIN=true MAYDAY_DATA_DIR=none java -jar $(JAR)
else
	MAYDAY_DEMO=true MAYDAY_DEV_LOGIN=true MAYDAY_DATA_DIR=none $(JAVA_DOCKER) -jar /opt/mayday/mayday.jar
endif

# PostgreSQL and the monitoring stack for a Mayday on this machine (IDE or `make local`). The Mayday container stops: port 8080 is for the host.
# Credentials of the local stack, created once on this machine with a random secret key. Never commit it (.gitignore).
local/local.env:
	@token=mdy_local_$$(openssl rand -hex 16); printf "%s\n" "# Credentials of the local stack on this machine. Created by make. Never commit this file." \
		"POSTGRES_USER=mayday" "POSTGRES_PASSWORD=mayday" \
		"MAYDAY_DATABASE_USER=mayday" "MAYDAY_DATABASE_PASSWORD=mayday" "ACME_DATABASE_USER=mayday" "ACME_DATABASE_PASSWORD=mayday" \
		"MAYDAY_SECRET_KEY=$$(openssl rand -hex 32)" \
		"MAYDAY_DEMO_ALERT_TOKEN=$$token" "MAYDAY_ALERT_TOKEN=$$token" "ACME_ALERT_TOKEN=$$token" > $@

stack: local/local.env
	-docker compose stop mayday
	MAYDAY_SCRAPE_TARGET=host.docker.internal:9091 MAYDAY_ALERT_WEBHOOK_URL=http://host.docker.internal:8080/api/v1/integrations/alertmanager \
		docker compose up -d --no-deps postgres alloy tempo loki mimir grafana

# Mayday from the jar with the settings of src/main/resources/application-local.yaml and the credentials of local/local.env, on the stack above.
local: build stack
ifdef HAVE_JAVA
	set -a; . ./local/local.env; set +a; SPRING_PROFILES_ACTIVE=local java -jar $(JAR)
else
	@echo "make local needs Java 21+ on this machine. Without it, run all in Docker: make up"; exit 1
endif

# The landing page is for customers. It must not show internal names: decision records, product briefs,
# repository instruction files, test classes, source files, repository links. It must not mention factories or the shop floor.
SITE_FORBIDDEN_WORDS := \badr[ _-]?[0-9]|docs/|decision records?|product briefs?|shop ?floor|factor(y|ies)|github\.com|__REPO__
SITE_FORBIDDEN_NAMES := PRODUCT\.md|AGENTS\.md|CLAUDE\.md|\b[A-Z][A-Za-z]+Test\b|\.kt\b

site-check:
	@! grep -rnEi '$(SITE_FORBIDDEN_WORDS)' site --include='*.html' --include='*.js' --include='*.css' || { echo "site/ shows internal or forbidden names (see docs/landing-page.md)"; exit 1; }
	@! grep -rnE '$(SITE_FORBIDDEN_NAMES)' site --include='*.html' --include='*.js' --include='*.css' || { echo "site/ shows internal file or test names (see docs/landing-page.md)"; exit 1; }

# Load test: 1,000 users against one pod-sized container (2 CPU, 2 GiB), outage seed, burst of 200 alerts. See load/README.md.
load: build
	USERS=$(or $(USERS),1000) DURATION=$(or $(DURATION),300) BURST=$(or $(BURST),200) SEED=$(or $(SEED),outage) load/run.sh

image:
	docker build -t mayday:local .

up: local/local.env
	docker compose up --build

down:
	docker compose down

clean:
	rm -rf build web/dist
