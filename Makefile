# Targets use local tools when present and Docker otherwise.
GRADLE := $(shell [ -x ./gradlew ] && echo ./gradlew || echo gradle)
# The web build generates its gRPC-Web client from ../proto, so Docker mounts the repository root.
NPM_DOCKER := docker run --rm -v "$(CURDIR)":/src -w /src/web node:24-alpine npm
GRADLE_DOCKER := docker run --rm -v "$(CURDIR)":/src -v mayday-gradle:/home/gradle/.gradle -w /src gradle:9-jdk25 gradle --no-daemon
JAVA_DOCKER := docker run --rm -it -p 8082:8082 -p 9090:9090 -e MAYDAY_PORT -e MAYDAY_PUBLIC_URL -v "$(CURDIR)/build/libs":/opt/mayday -e MAYDAY_DATA_DIR -e MAYDAY_DEMO -e SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI -e SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI --add-host=host.docker.internal:host-gateway eclipse-temurin:25-jre-alpine java
HAVE_NODE := $(shell command -v npm 2>/dev/null)
HAVE_JAVA := $(shell command -v java 2>/dev/null)
JAR := build/libs/mayday.jar
ISSUER := http://localhost:8081/realms/mayday

.PHONY: web build test e2e run demo keycloak gateway stack local image up down clean site-check load lint format

web:
ifdef HAVE_NODE
	cd web && npm ci && npm run build
else
	$(NPM_DOCKER) ci && $(NPM_DOCKER) run build
endif

build:
ifdef HAVE_JAVA
	$(GRADLE) bootJar
else
	$(GRADLE_DOCKER) bootJar
endif

# Contract and domain tests and the browser use-case tests run at the same time, after one compile.
test:
ifdef HAVE_JAVA
	$(MAKE) --no-print-directory web
	$(GRADLE) -q testClasses
	$(GRADLE) test & unit=$$!; $(E2E_ENV) $(GRADLE) e2e; e2e=$$?; wait $$unit && exit $$e2e
else
	docker run --rm -v "$(CURDIR)":/src -v mayday-gradle:/home/gradle/.gradle -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal --add-host=host.docker.internal:host-gateway -w /src gradle:9-jdk25 gradle --no-daemon test
endif

# Browser use-case tests (Playwright). Headless; `make e2e HEADED=1` shows the browser, SLOWMO=<ms> sets the delay per action.
E2E_ENV = MAYDAY_E2E_HEADED=$(if $(filter 1 true yes,$(HEADED)),true,false) MAYDAY_E2E_SLOWMO=$(SLOWMO)
e2e: web
	$(E2E_ENV) $(GRADLE) e2e

# Mayday on the host listens on 8082; Envoy serves the web interface (front-end container) at http://localhost:8080.
run: build gateway
ifdef HAVE_JAVA
	MAYDAY_PORT=8082 MAYDAY_PUBLIC_URL=http://localhost:8080 SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=$(ISSUER) java -jar $(JAR)
else
	MAYDAY_PORT=8082 MAYDAY_PUBLIC_URL=http://localhost:8080 SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=$(ISSUER) \
		SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI=http://host.docker.internal:8081/realms/mayday/protocol/openid-connect/certs $(JAVA_DOCKER) -jar /opt/mayday/mayday.jar
endif

# Keycloak of compose.yaml (realm local/keycloak/) at http://localhost:8081. Users sign in as admin, ana, sam, lee or vic with "<user>-password".
keycloak: local/local.env
	docker compose up -d --wait --no-deps keycloak

# Envoy of compose.yaml (local/envoy/envoy.yaml) at http://localhost:8080 with the front-end container and Keycloak,
# in front of a Mayday on the host ports 8082 and 9090.
gateway: keycloak
	docker compose up -d --build --no-deps frontend gateway


demo: build gateway
ifdef HAVE_JAVA
	MAYDAY_PORT=8082 MAYDAY_PUBLIC_URL=http://localhost:8080 MAYDAY_DEMO=true MAYDAY_DATA_DIR=none SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=$(ISSUER) java -jar $(JAR)
else
	MAYDAY_PORT=8082 MAYDAY_PUBLIC_URL=http://localhost:8080 MAYDAY_DEMO=true MAYDAY_DATA_DIR=none SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=$(ISSUER) \
		SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI=http://host.docker.internal:8081/realms/mayday/protocol/openid-connect/certs $(JAVA_DOCKER) -jar /opt/mayday/mayday.jar
endif

# PostgreSQL, the gateway and the monitoring stack for a Mayday on this machine (IDE or `make local`, HTTP port 8082). The Mayday container stops.
# Credentials of the local stack, created once on this machine with a random secret key. Never commit it (.gitignore).
local/local.env:
	@printf "%s\n" "# Credentials of the local stack on this machine. Created by make. Never commit this file." \
		"POSTGRES_USER=mayday" "POSTGRES_PASSWORD=mayday" \
		"MAYDAY_DATABASE_USER=mayday" "MAYDAY_DATABASE_PASSWORD=mayday" "ACME_DATABASE_USER=mayday" "ACME_DATABASE_PASSWORD=mayday" \
		"MAYDAY_SECRET_KEY=$$(openssl rand -hex 32)" \
		"KEYCLOAK_CLIENT_SECRET=mayday-secret" "MAYDAY_ALERT_CLIENT_ID=alertmanager" "MAYDAY_ALERT_CLIENT_SECRET=alertmanager-secret" > $@

stack: local/local.env
	-docker compose stop mayday
	MAYDAY_ALERT_WEBHOOK_URL=http://host.docker.internal:8082/api/v1/integrations/alertmanager \
		docker compose up -d --build --no-deps keycloak postgres postgres-exporter frontend gateway lgtm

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

lint:
	ktlint 'src/**/*.kt' 'acme-shop/**/*.kt'

format:
	ktlint --format 'src/**/*.kt' 'acme-shop/**/*.kt'
