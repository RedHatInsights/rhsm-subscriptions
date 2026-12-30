# Guide for "swatch-tally" Component Tests

## Nightly Tally Tests (temporary DB seeding)

Nightly tally CTs currently seed host-buckets **directly into the DB** (CT-only helper in `swatch-tally/ct/java/utils/`). This is intentionally isolated so it can be removed later.

DB connection can be overridden via env vars: `SWATCH_CT_DB_HOST`, `SWATCH_CT_DB_PORT`, `SWATCH_CT_DB_NAME`, `SWATCH_CT_DB_USER`, `SWATCH_CT_DB_PASSWORD`, `SWATCH_CT_DB_SSLMODE`.

## Running Tests Locally

### 1. Start Local Dependencies

Start the required local services using Docker Compose:

```bash
podman compose up -d kafka kafka-bridge kafka-setup wiremock db unleash
```

### 2. Run Component Tests

Execute tests for a specific service. For example, to run tests for `swatch-tally`:

```bash
./mvnw clean install -Pcomponent-tests -pl swatch-tally/ct -am
```

### Prefer a Local Tally Service, Then Fall Back to a Test-Managed Service

Start local dependencies, then optionally start Tally yourself using the component-test profile. Build and install Tally and its reactor dependencies first so Maven can resolve local snapshot artifacts such as rbac-client:

    ./mvnw -pl swatch-tally -am install -DskipTests

    SPRING_PROFILES_ACTIVE=api,worker,kafka-queue,local-ct \
      SERVER_PORT=8080 MANAGEMENT_SERVER_PORT=9000 \
      ./mvnw -pl swatch-tally spring-boot:run

Run a component test with automatic local detection:

    ./mvnw clean install -Pcomponent-tests -pl swatch-tally/ct -am \
      -Dtest=tests/TallyInstancesReportFiltersPaygTest \
      -Dsurefire.failIfNoSpecifiedTests=false \
      -Dswatch.component-tests.services.service.springboot.target=auto

The framework polls `http://localhost:8080` for a healthy Tally service and verifies
that its version endpoint reports artifact `swatch-tally`. If that check succeeds,
the test attaches to the existing process. If it fails, the framework starts its
usual test-managed service. Override the application and management URLs with
`-Dswatch.component-tests.services.service.springboot.base-url=...` and
`-Dswatch.component-tests.services.service.springboot.management-url=...` when the
local ports differ. To require a specific build, set
`-Dswatch.component-tests.services.service.springboot.expected-version=<abbreviated-git-sha>`.
Use the abbreviated commit SHA reported by the Tally version endpoint; the value
is compared exactly.

Attached mode does not start or stop the existing process or collect its logs. Use
`target=managed` (the default) when a test needs the framework to manage service
lifecycle or assert service logs. The configuration scope `services.service` matches
the `service` field name used by the Tally component tests.

## Running Tests Against OpenShift (Bonfire)

### 1. Deploy Dependencies in OpenShift

Deploy only the necessary dependencies for a specific service:

```bash
bonfire deploy rhsm \
  --source=appsre \
  --ref-env insights-production \
  --optional-deps-method none \
  --frontends false \
  --no-remove-resources app:rhsm \
  -p swatch-tally/RHSM_CONTRACTS_URL=http://wiremock-service:8000 \
  -p swatch-tally/INVENTORY_SECRET_KEY_NAME=swatch-tally-ct-hbi-db \
  --remove-dependencies swatch-tally/swatch-contracts \
  --remove-dependencies swatch-tally/host-inventory \
  --remove-dependencies swatch-tally/export-service \
  --component wiremock \
  --component rhsm \
  --component swatch-kafka-bridge \
  --component swatch-tally \
  --component swatch-tally-ct-hbi
```

### 2. Run Component Tests Against OpenShift

Execute tests for a specific service against the OpenShift environment. For example, to run tests for `swatch-tally`:

```bash
./mvnw clean install -Pcomponent-tests -pl swatch-tally/ct -am -Dswatch.component-tests.global.target=openshift
```

The key difference is the addition of the `-Dswatch.component-tests.global.target=openshift` parameter, which tells the test framework to target the OpenShift deployment instead of local containers.