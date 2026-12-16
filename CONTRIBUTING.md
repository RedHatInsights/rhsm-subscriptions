GitHub PR Labels
----------------
On creation a PR should be labelled as follows:

* `Dev` - needs developer review.
* `QE` - needs QE validation/review.
* `QE Unneeded` - does not need QE validation.

Additionally, the following labels are used to track PR status:

* `Dev/approved` - approved by all assigned developers.
* `QE/approved` - approved by all assigned QE members.
* `needs-update` - needs changes identified by Dev/QE review.
* `hold` - should not be merged for a reason that must be specified in a PR comment.
* `needs-rebase` - needs to incorporate changes in the target branch.

Preferred Package Structure
---------------------------

* config
* resource
  * http "entrypoints", extend resteasy Resource interfaces that are generated with openapi generator
  * resource should have an injected service and not inject a repository class directly
* model
  * Dtos and other pojos
* MapStruct mappers
* exception
  * extending Exception
* service
  * Business logic, orchestration, things that aren't appropriate in the other packages
  * entities should be converted to DTO in this layer prior to being returned to resource classes
  * kafka producer and consumers live here
  * umb communication lives here
  * interact with the database by having a service class inject a repository class
* repository
  * PanacheRepository and JpaRepository
  * JPA entities
    * Class names should have "Entity" suffix to differentiate them from their DTO counterparts
* security
  * authentication, authorization, RBAC, etc.
-------------
# Build

Requirements to build the repository are:
- Maven
- Java 17
- Podman with socket listening (instructions [here](#podman-installation-instructions)) / or Docker installed

Once we have all the requirements properly installed and configured, we can build the repository by doing:

```shell
./mvnw clean install
```

## IntelliJ IDEA Setup

### Build and Run Configuration

For a faster workflow, uncheck **Delegate IDE build/run actions to Maven** in _Settings_ →
_Build, Execution, Deployment_ → _Build Tools_ → _Maven_ → _Runner_. This lets IntelliJ
use its own compiler and test runner, avoiding Maven overhead.

### Running Tests from the IDE

You can run individual tests by clicking the gutter arrow next to a test class or method.
With Maven delegation disabled (see above), IntelliJ compiles and runs the test directly,
which is significantly faster.

If IntelliJ shows compilation errors in other modules, you can still run a test — IntelliJ
will compile the code required for that test and its dependencies, skipping unrelated
modules with errors.

### Annotation Processing

IntelliJ must have annotation processing enabled for Lombok, MapStruct, and Hibernate
metamodel generation to work. On first import, IntelliJ should auto-configure this from the
POMs. If prompted, enable annotation processing. You can verify this in _Settings_ →
_Build, Execution, Deployment_ → _Compiler_ → _Annotation Processors_.

### Generated Sources

This project uses OpenAPI and jsonschema2pojo to generate source code during Maven's
`generate-sources` phase. IntelliJ cannot generate these on its own, so you must run Maven
after a fresh clone or after `./mvnw clean`:

1. Reload the Maven project in IntelliJ (Ctrl+Shift+O)
2. Run the generate commands:
   ```shell
   ./mvnw clean generate-resources generate-sources
   ```

### Component Tests

Component test (ct) modules live under each service directory (e.g. `swatch-tally/ct/`) and
are only included by the `component-tests` Maven profile. Two setup steps are required to
work on them in IntelliJ:

**1. Activate the `component-tests` profile in IntelliJ:**

- Open the Maven tool window (_View_ → _Tool Windows_ → _Maven_)
- Expand _Profiles_
- Check `component-tests`
- Click the reload button (or press Ctrl+Shift+O) to reimport

Without this profile active, IntelliJ will not import the ct modules at all.

**2. Generate ct source code:**

Component tests generate models during Maven's `generate-test-sources` phase. Run this after
a fresh clone, after `./mvnw clean`, or any time the ct `target/` directory is missing:

```shell
./mvnw generate-test-sources -Pcomponent-tests
```

To generate for a single ct module (faster):

```shell
./mvnw generate-test-sources -pl swatch-tally/ct -Pcomponent-tests -am
```

### Running Component Tests Against a Local Development Service

When debugging a service, build and install its reactor dependencies before starting
dev mode; otherwise Maven may be unable to resolve local snapshot artifacts:

```shell
./mvnw -pl <service> -am install -DskipTests
```

Start the service using the command and ports documented in its development README.
Then run its component tests with the service-specific `target=auto` property to
attach when the local instance passes health and identity checks, falling back to
the test-managed process otherwise. The property scope uses the Java service field
name from the component-test base class. See
[the component-test framework guide](docs/component-tests.md) and the service's
`ct/README.md` for the exact command. Tests that inspect service
logs should use the default managed target.

### Avoiding Maven / IntelliJ Build Conflicts

Maven and IntelliJ both write annotation processor output (MapStruct impls, Hibernate
metamodel classes) to `target/generated-sources/annotations/`. If Maven has already generated
these files and IntelliJ tries to regenerate them, you will get an error like:

```
java: Internal error in the mapping processor: javax.annotation.processing.FilerException:
Attempt to recreate a file for type ...
```

To avoid this, follow these guidelines:

- **Day-to-day development:** Use IntelliJ's build and test runner normally. No special steps
  needed.
- **After running `./mvnw compile`, `test`, or `verify` from the CLI:** Reset the state for
  IntelliJ by running:
  1. Reload the Maven project in IntelliJ (Ctrl+Shift+O)
  2. Run the generate commands:
     ```shell
     ./mvnw clean generate-resources generate-sources
     ```
  3. If you are also working on component tests, follow up with:
     ```shell
     ./mvnw generate-test-sources -Pcomponent-tests
     ```

-------------
# Code Style

- Disable wildcard imports

To disable it in the IntelliJ IDEA editor, navigate to _Editor_ -> _Code Style_ -> _Java_ -> _Imports_
and set _Class count to use import with '\*'_ to `999`. Do the same with _Names count to use static import with '\*'_.

-------------
# Formatting

Before submitting pull requests, remember to format your changes using:

```shell
./mvnw spotless:apply
```

Otherwise, the CI will detect your changes are not formatted and reject your pull request.

## Pre-commit Hooks (Recommended)

This repository includes pre-commit hooks that automatically format your Java code before each commit. This ensures consistent code formatting across the project.

### Setup

1. **Install pre-commit** (if not already installed):
   ```shell
   pip install pre-commit
   # or with pipx (recommended)
   pipx install pre-commit
   ```

2. **Install the pre-commit hooks**:
   ```shell
   pre-commit install
   ```

### How it works

The pre-commit hooks will automatically:
- Run `./mvnw spotless:apply` to format your Java code before each commit
- Run `./mvnw spotless:check` to verify formatting is correct
- Run `./mvnw checkstyle:checkstyle` to validate code style compliance
- Block the commit if formatting or style issues are found

### Manual execution

You can also run the hooks manually:
- `pre-commit run --all-files` - Run all hooks on all files
- `pre-commit run spotless-apply` - Just apply formatting
- `pre-commit run spotless-check` - Just check formatting
- `pre-commit run checkstyle` - Just run checkstyle validation

### Benefits

- **Automatic formatting**: No need to remember to run spotless manually
- **Consistent code style**: Ensures all commits follow the same formatting rules
- **Style validation**: Catches checkstyle violations before they reach CI
- **CI compatibility**: Prevents formatting and style-related CI failures
- **Efficient**: Only processes Java files, skips other file types

-------------
# DB migrations

We use [Liquibase](https://docs.liquibase.com/) to manage database schemas. Each service owns its
changelog and runs it through its framework's native integration: Spring Boot Liquibase or the
Quarkus `quarkus-liquibase` extension. Add changesets to the owning service's changelog.

For local Quarkus services that support a separate migration run, use:

```shell
make run-migrations <service>
```

See the [Quarkus profiles guide](docs/quarkus-profiles.md) for the supported services and details.
The old shared Liquibase CLI has been removed and the `swatch-database` deployment component remains
the PostgreSQL provider.

DB migrations should be written to roll back cleanly (exceptions should be discussed with the team).

To generate a new changeset, you can use a helper script in `bin/`:

```shell
bin/liquibase-new-changeset.sh change set description
```

-------------
# swatch-product-configuration

Directory structure: `$Platform/$Subscription_Name.yaml` (e.g. RHEL/RHEL_for_x86.yaml).

Use camel case for yaml properties that need to be serialized into the `com.redhat.swatch.configuration.registry` object definitions.

The `includedSubscriptions` property only applies to metrics that aren't sourced from prometheus.  It's used to prevent double counting capacity.

-------------
# Podman installation instructions

Since we're using Testcontainers to set up services during test execution, besides installing podman, you also need to enable podman socket with
Docker REST API.

First, you need to install podman. For Linux systems, you need to do:

```shell
sudo dnf install podman podman-docker
```

In other systems, follow [the official site guide](https://podman.io/docs/installation) to install podman.

Once installed, you need to enable the podman socket with Docker REST API with systemd (only needs to be done once):

```shell
systemctl --user enable podman.socket --now
```

In systems when systemd is not running (WSL etc), instead of the above command, you need to do:

```shell
podman system service --time=0
```

Then, you can obtain the path of the socket with the following command:

```shell
$ podman info | grep -A2 'remoteSocket'

remoteSocket:
  path: /path/to/podman.sock
```

Finally, you need to configure the DOCKER_HOST environment property, so Testcontainers use it:

```shell
export DOCKER_HOST=unix:///run/user/${UID}/podman/podman.sock
```

-------------
# Spring Boot to Quarkus migration tips

This section aims to add some tips of known differences between Spring Boot and Quarkus, and how to migrate it.

### **kafka**: `KafkaTemplate.send` (Spring Boot) is not the same than `Emitter.send` (Quarkus)

The `KafkaTemplate.send` method is blocking where `Emitter.send` is not.
Actually, if you don't handle the response from `Emitter.send`, the message might not be sent.
The correct equivalent method in Quarkus is `MutinyEmitter.sendAndWait` and it needs to be used by a method annotated with `@Blocking`.

### **kafka**: does not support chain transactions with Hibernate ORM

Related to https://github.com/quarkusio/quarkus/issues/40530
An alternative solution is to use [the Outbox Pattern](https://spring.io/blog/2023/10/24/a-use-case-for-transactions-adapting-to-transactional-outbox-pattern), where we first insert the data into the database in a single
transaction, then query the data again and send the message. If the message fails to be sent, we delete the created
record in database.
Example:

```java
@ApplicationScoped
public class NewAuthorConsumer {

    @Channel("new-book-out")
    Emitter<String> emitter;
    @Inject AuthorService authorService;

    @Incoming("new-author-in")
    Uni<Void> consume(Message<String> message) {
        // db tx 1 to create the author
        var id = authorService.handleAuthor(message.getPayload());
        // db tx 2 to query the author (this is just an example)
        var name = authorService.getAuthorName(id);
        return emitter.send(name).onFailure()
            .recoverWithUni(ex -> {
                 // failed to send
                 // db tx 3 to delete the author
                 authorService.deleteAuthor(id);
                 message.nack(ex);
            })
            .onItem().transformToUni(unused -> message.ack());
    }
}
```

### **kafka**: the Channel metrics are disabled by default

To enable, we need to add the following property:

```
# Enable Kafka metrics
smallrye.messaging.observation.enabled=true
```

More info in [here](https://quarkus.io/guides/kafka#channel-metrics).

This property will expose the following metrics with prefix `quarkus_messaging_message_*`.

### **data**: the repository `save` method (Spring Boot) is not the same than the panache `persist` method (Quarkus)

The repository `save` method (Spring Boot) is doing much more than the panache `persist` method (Quarkus) which is the standard JPA operation:

```java
@Transactional
public <S extends T> S save(S entity) {
    Assert.notNull(entity, "Entity must not be null");
    if (this.entityInformation.isNew(entity)) {
        this.entityManager.persist(entity);
        return entity;
    } else {
        return this.entityManager.merge(entity);
    }
}
```

When using the panache `persist` method:
- If the entity is attached to the persistence context (it was loaded using `find` or similar), then it will update this entity
- if the entity is not attached to the persistence context, then it will insert this record into the database

Therefore, when we create an entity with an identifier that already exists in database:

```java
Offering entity = new Offering("MW0001"); // where "MW0001" already exists on database
entity.setDescription("update this field");

// then, in Spring:
offeringRepository.save(entity); // this will work ok and the existing record will be updated
// but, in Quarkus:
offeringRepository.persist(entity); // this will cause a ConstraintViolationException when the transaction ends because a new entity was inserted (with the same primary key)
```

The correct approach would be:

```java
Offering entity = offeringRepository.findByIdOptional("MW0001").orElseGet(() -> new Offering("MW0001"));
offeringRepository.persist(entity);
```

Note that it's also possible to use the `merge` operation in Quarkus, so the entity is updated if it does exist or creates it.
However, the use of `merge` is not recommended as it brings some drawbacks like it does not work well when the entity uses autogenerated identifiers.

### **data**: logging queries

In Quarkus, we need to add:

```
quarkus.hibernate-orm.log.sql=${LOGGING_SHOW_SQL_QUERIES:false}
```

Where "LOGGING_SHOW_SQL_QUERIES" is the common property that we use for all our services (Spring Boot and Quarkus services).

### **rest-client**: default timeout is set to 30 seconds

In Spring Boot, we're using the Apache HTTP client for the REST client implementations with no request timeouts, where, in Quarkus, the default timeout is 30 seconds.
This can lead into different behaviour when using the REST Client in Spring Boot and Quarkus, that might need to increase the timeout in Quarkus like:

```
# Setting up the timeout to 2 minutes instead of 30 seconds (default)
quarkus.rest-client."com.redhat.swatch.clients.subscription.api.resources.SearchApi".read-timeout=120000
```

### **rest-client**: will throw an ProcessingException exception under some circumstances

So, catch the ProcessingException exception as well as the ApiException one (for generated clients) to be sure, you catch all the errors.

### **rest-client**: will remove the trailing slash in paths located at class level

The Quarkus REST Client extension is magically removing the trailing slash when the `@Path` annotation is used at class level. For example, having the following REST interface:

```java
@RegisterRestClient
@Path("/access/")
public interface ClientApi {
    @GET
    String ping();
}
```

Internally, the Quarkus REST Client extension will modify the path from "/access/" to "/access" which would make some servers to not found the endpoint.
The workaround is to move the `@Path` annotation at method level:
```java
@RegisterRestClient
public interface ClientApi {
    @GET
    @Path("/access/")
    String ping();
}
```

Now, the URL will be correctly set by preserving the trailing slash.

Note that since we're using the OpenAPI generator to generate the REST Client interfaces, we can't easily change where to put the `@Path` annotation. The only workaround that I'm aware is to configure the API manifest to include different endpoints in the same client interface:
```java
@RegisterRestClient
@Path("/common")
public interface ClientApi {
  @GET
  @Path("/access/")
  String ping();

  @GET
  @Path("/other")
  String other();
}
```

### **fault-tolerance**: Quarkus does not have a configurable exponential backoff retry strategy

In Spring Boot, we created a RetryTemplate bean where we could configure it using some properties:

```java
@Bean
public RetryTemplate subscriptionServiceRetryTemplate(
    ApplicationProperties applicationProperties) {

  return new RetryTemplateBuilder()
      .maxAttempts(applicationProperties.getSubscription().getMaxRetryAttempts())
      .exponentialBackoff(
          applicationProperties.getSubscription().getBackOffInitialInterval().toMillis(),
          applicationProperties.getSubscription().getBackOffMultiplier(),
          applicationProperties.getSubscription().getBackOffMaxInterval().toMillis())
      .notRetryOn(UnretryableException.class)
      .build();
}
```

In Quarkus, the official way to retry operations in Quarkus is described in [here](https://quarkus.io/guides/smallrye-fault-tolerance#adding-resiliency-retries).
Where we can also configure it to use an exponential backoff strategy, for example:

```java
public class CoffeeResource {
    ...
    @GET
    @Retry(maxRetries = 4)
    @ExponentialBackoff(factor = 2, maxDelay = 10000, maxDelayUnit = ChronoUnit.MILLIS)
    public List<Coffee> coffees() {
        ...
    }
    ...
}
```

Unfortunately, this brings some limitations:

- We can't configure the `@Retry` and `@ExponentialBackoff` annotations using the properties
- The Smallrye programmatically API could be used, but we would need to alter our logic to use it

Therefore, we have built our custom `@RetryWithExponentialBackoff` annotation to address these limitations:

```java
  @RetryWithExponentialBackoff(
      maxRetries = "${SUBSCRIPTION_MAX_RETRY_ATTEMPTS:4}",
      delay = "${SUBSCRIPTION_BACK_OFF_INITIAL_INTERVAL:1000ms}",
      maxDelay = "${SUBSCRIPTION_BACK_OFF_MAX_INTERVAL:64s}",
      factor = "${SUBSCRIPTION_BACK_OFF_MULTIPLIER:2}")
  public List<Subscription> getSubscriptionsByOrgId(String orgId, int index, int pageSize) {
     ...
  }
```

To use this annotation `@RetryWithExponentialBackoff`, you need to import the library `swatch-common-smallrye-fault-tolerance`.

### **micrometer**: out of memory exceptions in tests

Quarkus brings a known issue (see [here](https://github.com/quarkusio/quarkus/issues/24210#issuecomment-1064833013)) when running tests with micrometer enabled causing out of memory issues while also using the QuarkusTestResource implementations.

To workaround this issue, we need to disable micrometer in tests by adding the following properties:

```
%test.quarkus.micrometer.binder.jvm=false
%test.quarkus.micrometer.binder.http-client.enabled=false
%test.quarkus.micrometer.binder.http-server.enabled=false
%test.quarkus.micrometer.binder.messaging.enabled=false
%test.quarkus.micrometer.binder.mp-metrics.enabled=false
```
