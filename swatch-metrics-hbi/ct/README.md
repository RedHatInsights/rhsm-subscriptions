# Guide for "swatch-metrics-hbi" Component Tests

## Running Tests Locally

### 1. Start Local Dependencies

Start the required local services using Docker Compose:

```bash
podman compose up -d kafka kafka-bridge kafka-setup unleash db
```

This starts the local Kafka, Kafka Bridge, Unleash, and database dependencies used by the tests.

### 2. Run Component Tests

Execute tests for a specific service. For example, to run tests for `swatch-metrics-hbi`:

```bash
./mvnw clean install -Pcomponent-tests -pl swatch-metrics-hbi/ct -am
```

### Prefer a Local Quarkus Service, Then Fall Back to a Test-Managed Service

Start dependencies and, in a separate terminal, start `swatch-metrics-hbi` in
Quarkus dev mode. Its `%dev` configuration uses port 8015 and the management
interface uses port 9000:

    ./mvnw -pl swatch-metrics-hbi quarkus:dev

Run a component test with automatic local detection:

    ./mvnw clean install -Pcomponent-tests -pl swatch-metrics-hbi/ct -am \
      -Dtest=MetricsHbiApiComponentTest \
      -Dsurefire.failIfNoSpecifiedTests=false \
      -Dswatch.component-tests.services.service.quarkus.target=auto

The framework checks management health at `http://localhost:9000/health` and
checks that
`http://localhost:8015/api/swatch-metrics-hbi/internal/openapi` identifies the
service as `Swatch Metrics HBI Internal API`. If both checks pass, it attaches
to the local process; otherwise, it starts the usual test-managed Quarkus process.
The URLs are set in `test.properties`. Override them with
`-Dswatch.component-tests.services.service.quarkus.base-url=...` and
`-Dswatch.component-tests.services.service.quarkus.management-url=...` if your local
ports differ. Attached mode does not start or stop the external process and cannot
collect its logs, so use the default managed target for tests that inspect service
logs.

## Running Tests Against OpenShift (Bonfire)

### 1. Deploy Dependencies in OpenShift

Deploy only the necessary dependencies for a specific service. For example, for `swatch-metrics-hbi` (which only requires wiremock and kafka bridge, as Kafka comes by default):

```bash
bonfire deploy rhsm --source=appsre --ref-env insights-stage --component swatch-metrics-hbi --component swatch-kafka-bridge --component rhsm --component wiremock --no-remove-resources app:rhsm
```

### 2. Run Component Tests Against OpenShift

Execute tests for a specific service against the OpenShift environment. For example, to run tests for `swatch-metrics-hbi`:

```bash
./mvnw clean install -Pcomponent-tests -pl swatch-metrics-hbi/ct -am -Dswatch.component-tests.global.target=openshift
```

The key difference is the addition of the `-Dswatch.component-tests.global.target=openshift` parameter, which tells the test framework to target the OpenShift deployment instead of local containers.