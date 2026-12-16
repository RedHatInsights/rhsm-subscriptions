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
package com.redhat.swatch.component.tests.resources.quarkus;

import static com.redhat.swatch.component.tests.utils.Ports.DEFAULT_HTTP_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.MANAGEMENT_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.SECURITY_HEADERS;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.SERVER_PORT_PROPERTY;

import com.redhat.swatch.component.tests.configuration.quarkus.QuarkusServiceConfiguration;
import com.redhat.swatch.component.tests.configuration.quarkus.QuarkusServiceConfigurationBuilder;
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

public class LocalQuarkusManagedResource extends DevProcessManagedResource {

  private static final List<String> ERRORS =
      Arrays.asList(
          "Failed to start application",
          "Failed to load config value of type class",
          "Quarkus may already be running or the port is used by another application",
          "One or more configuration errors have prevented the application from starting",
          "Attempting to start live reload endpoint to recover from previous Quarkus startup failure",
          "Dev mode process did not complete successfully",
          "Failed to run",
          "BUILD FAILURE");

  private static final String MANAGEMENT_PORT_PROPERTY = "quarkus.management.port";

  protected Map<String, String> propertiesToOverwrite = new HashMap<>();

  private final HttpClient httpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  private final LoggingHandler emptyLoggingHandler =
      new LoggingHandler() {
        @Override
        protected void handle() {}
      };

  private QuarkusServiceConfiguration serviceConfiguration;
  private boolean existingService;
  private URI existingBaseUri;
  private URI existingManagementUri;

  private int assignedHttpPort;
  private Integer assignedDebugPort;
  private Map<Integer, Integer> assignedCustomPorts;

  public LocalQuarkusManagedResource(String service) {
    super(service);
  }

  @Override
  protected String getDevModeCommand() {
    return "quarkus:dev";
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
    QuarkusServiceConfiguration configuration =
        context.getConfigurationAs(QuarkusServiceConfiguration.class);
    return configuration.getExpectedLog();
  }

  @Override
  protected List<String> getExpectedErrorLogs() {
    return ERRORS;
  }

  @Override
  protected void init(ServiceContext context) {
    super.init(context);
    context.loadCustomConfiguration(
        QuarkusServiceConfiguration.class, new QuarkusServiceConfigurationBuilder());
    serviceConfiguration = context.getConfigurationAs(QuarkusServiceConfiguration.class);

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
            "No matching local service at %s (%s); " + "starting a test-managed service",
            existingBaseUri,
            exception.getMessage());
      }
    } else if (!"managed".equalsIgnoreCase(target)) {
      throw new IllegalArgumentException("Unsupported Quarkus service target: " + target);
    }

    assignPorts();
  }

  @Override
  protected void configureCommand(List<String> command) {
    Map<String, String> runtimeProperties = new HashMap<>(context.getOwner().getProperties());
    runtimeProperties.putAll(propertiesToOverwrite);
    runtimeProperties.entrySet().stream()
        .map(e -> "-D" + e.getKey() + "=" + e.getValue())
        .forEach(command::add);

    command.add("-Dquarkus.console.enabled=false");

    if (context.isDebug()) {
      assignedDebugPort = SocketUtils.findAvailablePort(context.getOwner());
      command.add("-Ddebug=" + assignedDebugPort);
      command.add("-Dsuspend");
    }
  }

  private void configureExistingService(boolean autoTarget) {
    String baseUrl = serviceConfiguration.getBaseUrl();
    if (baseUrl == null || baseUrl.isBlank()) {
      if (!autoTarget) {
        throw new IllegalArgumentException(
            "quarkus.base-url is required when target=existing for " + context.getName());
      }
      baseUrl = "http://localhost:" + DEFAULT_HTTP_PORT;
    }

    existingBaseUri = parseHttpUri(baseUrl, "quarkus.base-url");
    String managementUrl = serviceConfiguration.getManagementUrl();
    existingManagementUri =
        managementUrl == null || managementUrl.isBlank()
            ? withPort(existingBaseUri, MANAGEMENT_PORT)
            : parseHttpUri(managementUrl, "quarkus.management-url");
    if (!existingBaseUri.getHost().equals(existingManagementUri.getHost())) {
      throw new IllegalArgumentException(
          "The application and management URLs must use the same host for " + context.getName());
    }

    String expectedTitle = serviceConfiguration.getExpectedOpenApiTitle();
    if (expectedTitle == null || expectedTitle.isBlank()) {
      throw new IllegalArgumentException(
          "quarkus.expected-openapi-title is required when " + "target=auto or target=existing");
    }
  }

  private void validateExistingService() {
    validateHealth();
    validateOpenApiIdentity();
  }

  private void validateHealth() {
    URI healthUri = endpoint(existingManagementUri, serviceConfiguration.getHealthPath());
    HttpResponse<String> health = sendGet(healthUri, false);
    if (health.statusCode() != 200) {
      throw new IllegalStateException(
          "Existing Quarkus health check at "
              + healthUri
              + " returned HTTP "
              + health.statusCode());
    }
  }

  private void validateOpenApiIdentity() {
    URI openApiUri = endpoint(existingBaseUri, serviceConfiguration.getOpenApiPath());
    HttpResponse<String> openApi = sendGet(openApiUri, true);
    if (openApi.statusCode() != 200) {
      throw new IllegalStateException(
          "Existing Quarkus OpenAPI check at "
              + openApiUri
              + " returned HTTP "
              + openApi.statusCode());
    }

    try {
      String actualTitle =
          JsonUtils.getObjectMapper().readTree(openApi.body()).path("info").path("title").asText();
      String expectedTitle = serviceConfiguration.getExpectedOpenApiTitle();
      if (!expectedTitle.equals(actualTitle)) {
        throw new IllegalStateException(
            "Expected OpenAPI title " + expectedTitle + " but found " + actualTitle);
      }
    } catch (java.io.IOException exception) {
      throw new IllegalStateException("Could not parse Quarkus OpenAPI response", exception);
    }
  }

  private HttpResponse<String> sendGet(URI uri, boolean requestJson) {
    HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5));
    SECURITY_HEADERS.forEach(requestBuilder::header);
    if (requestJson) {
      requestBuilder.header("Accept", "application/json");
    }
    try {
      return httpClient.send(requestBuilder.GET().build(), HttpResponse.BodyHandlers.ofString());
    } catch (java.io.IOException exception) {
      throw new IllegalStateException("Could not reach existing service at " + uri, exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while checking existing service at " + uri, exception);
    }
  }

  private static URI endpoint(URI baseUri, String path) {
    if (path == null || !path.startsWith("/")) {
      throw new IllegalArgumentException("Quarkus endpoint paths must start with '/'");
    }
    return URI.create(baseUri.toString().replaceAll("/+$", "") + path);
  }

  private static URI parseHttpUri(String value, String property) {
    URI uri = URI.create(value);
    String path = uri.getPath();
    if (!"http".equalsIgnoreCase(uri.getScheme())
        || uri.getHost() == null
        || (path != null && !path.isEmpty() && !"/".equals(path))
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      throw new IllegalArgumentException(property + " must be an absolute HTTP origin URL");
    }
    return uri;
  }

  private static URI withPort(URI uri, int port) {
    try {
      return new URI(uri.getScheme(), null, uri.getHost(), port, null, null, null);
    } catch (java.net.URISyntaxException exception) {
      throw new IllegalArgumentException("Could not create management URL from " + uri, exception);
    }
  }

  private void assignPorts() {
    assignedHttpPort = getOrAssignPortByProperty(SERVER_PORT_PROPERTY);
    propertiesToOverwrite.put(SERVER_PORT_PROPERTY, "" + assignedHttpPort);
    this.assignedCustomPorts = assignCustomPorts();
  }

  protected Map<Integer, Integer> assignCustomPorts() {
    Map<Integer, Integer> customPorts = new HashMap<>();
    int assignedManagementPort = getOrAssignPortByProperty(MANAGEMENT_PORT_PROPERTY);
    propertiesToOverwrite.put(MANAGEMENT_PORT_PROPERTY, "" + assignedManagementPort);
    customPorts.put(MANAGEMENT_PORT, assignedManagementPort);
    return customPorts;
  }
}
