/*
 * Copyright Red Hat, Inc.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Red Hat trademarks are not licensed under GPLv3. No permission is
 * granted to use or replicate Red Hat trademarks that are incorporated
 * in this software or its documentation.
 */
package com.redhat.swatch.component.tests.resources.springboot;

import static com.redhat.swatch.component.tests.utils.Ports.DEFAULT_HTTP_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.MANAGEMENT_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.SECURITY_HEADERS;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.SERVER_PORT_PROPERTY;

import com.redhat.swatch.component.tests.configuration.springboot.SpringBootServiceConfiguration;
import com.redhat.swatch.component.tests.configuration.springboot.SpringBootServiceConfigurationBuilder;
import com.redhat.swatch.component.tests.core.ServiceContext;
import com.redhat.swatch.component.tests.logging.Log;
import com.redhat.swatch.component.tests.logging.LoggingHandler;
import com.redhat.swatch.component.tests.resources.process.DevProcessManagedResource;
import com.redhat.swatch.component.tests.utils.JsonUtils;
import com.redhat.swatch.component.tests.utils.SocketUtils;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class LocalSpringBootManagedResource extends DevProcessManagedResource {

  private static final List<String> ERRORS =
      Arrays.asList(
          "APPLICATION FAILED TO START",
          "Error starting ApplicationContext",
          "Failed to configure a DataSource",
          "Web server failed to start",
          "Port .* was already in use");

  private static final String MANAGEMENT_PORT_PROPERTY = "management.server.port";
  private static final String SPRING_PROFILES_ACTIVE_PROPERTY = "spring.profiles.active";

  private static final String SERVICE_ARGUMENTS = "spring-boot.run.arguments";
  private static final String JVM_ARGUMENTS = "spring-boot.run.jvmArguments";

  protected Map<String, String> propertiesToOverwrite = new HashMap<>();

  private final HttpClient httpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  private final LoggingHandler emptyLoggingHandler =
      new LoggingHandler() {
        @Override
        protected void handle() {}
      };

  private boolean existingService;
  private URI existingBaseUri;
  private URI existingManagementUri;
  private SpringBootServiceConfiguration serviceConfiguration;

  private int assignedHttpPort;
  private Integer assignedDebugPort;
  private Map<Integer, Integer> assignedCustomPorts;

  public LocalSpringBootManagedResource(String service) {
    super(service);
  }

  @Override
  public int getMappedPort(int port) {
    if (existingService) {
      URI uri = port == MANAGEMENT_PORT ? existingManagementUri : existingBaseUri;
      if (uri.getPort() >= 0) {
        return uri.getPort();
      }
      return port == MANAGEMENT_PORT ? MANAGEMENT_PORT : DEFAULT_HTTP_PORT;
    }

    return Optional.ofNullable(assignedCustomPorts.get(port)).orElse(assignedHttpPort);
  }

  @Override
  public String getHost() {
    return existingService ? existingBaseUri.getHost() : super.getHost();
  }

  @Override
  protected LoggingHandler getLoggingHandler() {
    return existingService ? emptyLoggingHandler : super.getLoggingHandler();
  }

  @Override
  public void start() {
    if (existingService) {
      validateExistingService();
      return;
    }

    super.start();
  }

  @Override
  public void stop() {
    if (!existingService) {
      super.stop();
    }
  }

  @Override
  public boolean isRunning() {
    if (!existingService) {
      return super.isRunning();
    }

    try {
      validateExistingService();
      return true;
    } catch (RuntimeException exception) {
      return false;
    }
  }

  public String getExpectedLog() {
    return context.getConfigurationAs(SpringBootServiceConfiguration.class).getExpectedLog();
  }

  @Override
  protected List<String> getExpectedErrorLogs() {
    return ERRORS;
  }

  @Override
  protected String getDevModeCommand() {
    return "spring-boot:run";
  }

  @Override
  protected void init(ServiceContext context) {
    super.init(context);
    context.loadCustomConfiguration(
        SpringBootServiceConfiguration.class, new SpringBootServiceConfigurationBuilder());
    serviceConfiguration = context.getConfigurationAs(SpringBootServiceConfiguration.class);
    String target = serviceConfiguration.getTarget();
    if ("existing".equalsIgnoreCase(target)) {
      configureExistingService(false);
      validateExistingService();
      existingService = true;
      return;
    }

    if ("auto".equalsIgnoreCase(target)) {
      configureExistingService(true);
      try {
        validateExistingService();
        existingService = true;
        Log.info(context.getOwner(), "Attaching to existing local service at %s", existingBaseUri);
        return;
      } catch (RuntimeException exception) {
        Log.info(
            context.getOwner(),
            "No matching local service at %s (%s); starting a test-managed service",
            existingBaseUri,
            exception.getMessage());
      }
    } else if (!"managed".equalsIgnoreCase(target)) {
      throw new IllegalArgumentException("Unsupported Spring Boot service target: " + target);
    }

    assignPorts();
    configureSpringProfiles();
  }

  @Override
  protected void configureCommand(List<String> command) {
    // first, add the JVM arguments to debug if enabled
    if (context.isDebug()) {
      assignedDebugPort = SocketUtils.findAvailablePort(context.getOwner());
      addArguments(
          JVM_ARGUMENTS,
          "-Xdebug -Xrunjdwp:transport=dt_socket,server=y,suspend=y,address=" + assignedDebugPort);
    }

    Map<String, String> runtimeProperties = new HashMap<>(context.getOwner().getProperties());
    runtimeProperties.putAll(propertiesToOverwrite);
    runtimeProperties.entrySet().stream()
        .map(e -> "-D" + e.getKey() + "=" + e.getValue())
        .forEach(command::add);
  }

  private void assignPorts() {
    assignedHttpPort = getOrAssignPortByProperty(SERVER_PORT_PROPERTY);
    addArguments(SERVICE_ARGUMENTS, "--" + SERVER_PORT_PROPERTY + "=" + assignedHttpPort);
    this.assignedCustomPorts = assignCustomPorts();
  }

  protected Map<Integer, Integer> assignCustomPorts() {
    Map<Integer, Integer> customPorts = new HashMap<>();
    int assignedManagementPort = getOrAssignPortByProperty(MANAGEMENT_PORT_PROPERTY);
    addArguments(JVM_ARGUMENTS, "-D" + MANAGEMENT_PORT_PROPERTY + "=" + assignedManagementPort);
    customPorts.put(MANAGEMENT_PORT, assignedManagementPort);
    return customPorts;
  }

  private void configureExistingService(boolean autoTarget) {
    String baseUrl = serviceConfiguration.getBaseUrl();
    if (baseUrl == null || baseUrl.isBlank()) {
      if (!autoTarget) {
        throw new IllegalArgumentException(
            "springboot.base-url is required when target=existing for " + context.getName());
      }
      baseUrl = "http://localhost:" + DEFAULT_HTTP_PORT;
    }

    existingBaseUri = parseHttpUri(baseUrl, "springboot.base-url");
    String managementUrl = serviceConfiguration.getManagementUrl();
    existingManagementUri =
        managementUrl == null || managementUrl.isBlank()
            ? withPort(existingBaseUri, MANAGEMENT_PORT)
            : parseHttpUri(managementUrl, "springboot.management-url");

    if (!existingBaseUri.getHost().equals(existingManagementUri.getHost())) {
      throw new IllegalArgumentException(
          "The application and management URLs must use the same host for " + context.getName());
    }
  }

  private void validateExistingService() {
    URI healthUri = endpoint(existingManagementUri, "/health");
    HttpResponse<String> health = sendGet(healthUri);
    if (health.statusCode() != 200) {
      throw new IllegalStateException(
          "Existing service management health check at "
              + healthUri
              + " returned HTTP "
              + health.statusCode());
    }

    String expectedArtifact = serviceConfiguration.getExpectedArtifact();
    String expectedVersion = serviceConfiguration.getExpectedVersion();
    if ((expectedArtifact != null && !expectedArtifact.isBlank())
        || (expectedVersion != null && !expectedVersion.isBlank())) {
      String versionPath = serviceConfiguration.getVersionPath();
      if (versionPath == null || !versionPath.startsWith("/")) {
        throw new IllegalArgumentException(
            "springboot.version-path must be configured as an absolute path when "
                + "artifact or version validation is enabled");
      }
      URI versionUri = endpoint(existingBaseUri, versionPath);
      HttpResponse<String> version = sendGet(versionUri);
      if (version.statusCode() != 200) {
        throw new IllegalStateException(
            "Existing service version check at "
                + versionUri
                + " returned HTTP "
                + version.statusCode());
      }

      try {
        var build = JsonUtils.getObjectMapper().readTree(version.body()).path("build");
        if (expectedArtifact != null
            && !expectedArtifact.isBlank()
            && !expectedArtifact.equals(build.path("artifact").asText())) {
          throw new IllegalStateException(
              "Expected service artifact "
                  + expectedArtifact
                  + " but found "
                  + build.path("artifact").asText());
        }
        if (expectedVersion != null
            && !expectedVersion.isBlank()
            && !expectedVersion.equals(build.path("version").asText())) {
          throw new IllegalStateException(
              "Expected service version "
                  + expectedVersion
                  + " but found "
                  + build.path("version").asText());
        }
      } catch (java.io.IOException exception) {
        throw new IllegalStateException(
            "Could not parse existing service version response", exception);
      }
    }
  }

  private HttpResponse<String> sendGet(URI uri) {
    HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5));
    SECURITY_HEADERS.forEach(requestBuilder::header);
    HttpRequest request = requestBuilder.GET().build();
    try {
      return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (java.io.IOException exception) {
      throw new IllegalStateException("Could not reach existing service at " + uri, exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while checking existing service at " + uri, exception);
    }
  }

  private static URI endpoint(URI baseUri, String path) {
    return URI.create(baseUri.toString().replaceAll("/+$", "") + path);
  }

  private static URI parseHttpUri(String value, String property) {
    URI uri = URI.create(value);
    if (!"http".equalsIgnoreCase(uri.getScheme())
        || uri.getHost() == null
        || hasNonOriginPath(uri)
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      throw new IllegalArgumentException(property + " must be an absolute HTTP origin URL");
    }
    return uri;
  }

  private static boolean hasNonOriginPath(URI uri) {
    String path = uri.getPath();
    return path != null && !path.isEmpty() && !"/".equals(path);
  }

  private static URI withPort(URI uri, int port) {
    try {
      return new URI(uri.getScheme(), null, uri.getHost(), port, null, null, null);
    } catch (java.net.URISyntaxException exception) {
      throw new IllegalArgumentException("Could not create management URL from " + uri, exception);
    }
  }

  private void configureSpringProfiles() {
    addArguments(
        JVM_ARGUMENTS, "-D" + SPRING_PROFILES_ACTIVE_PROPERTY + "=api,worker,kafka-queue,local-ct");
  }

  private void addArguments(String property, String argument) {
    String previous = propertiesToOverwrite.get(property);
    if (previous != null) {
      argument = previous + " " + argument;
    }

    propertiesToOverwrite.put(property, argument);
  }
}
