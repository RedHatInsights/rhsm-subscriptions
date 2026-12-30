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

import static com.redhat.swatch.component.tests.utils.SwatchUtils.MANAGEMENT_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.SERVER_PORT_PROPERTY;

import com.redhat.swatch.component.tests.configuration.springboot.SpringBootServiceConfiguration;
import com.redhat.swatch.component.tests.configuration.springboot.SpringBootServiceConfigurationBuilder;
import com.redhat.swatch.component.tests.core.ServiceContext;
import com.redhat.swatch.component.tests.resources.process.LocalAttachableDevProcessManagedResource;
import com.redhat.swatch.component.tests.utils.JsonUtils;
import com.redhat.swatch.component.tests.utils.SocketUtils;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.core.JacksonException;

public class LocalSpringBootManagedResource extends LocalAttachableDevProcessManagedResource {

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

  private SpringBootServiceConfiguration serviceConfiguration;
  private int assignedHttpPort;
  private Integer assignedDebugPort;
  private Map<Integer, Integer> assignedCustomPorts;

  public LocalSpringBootManagedResource(String service) {
    super(service);
  }

  @Override
  protected int getManagedPort(int port) {
    return Optional.ofNullable(assignedCustomPorts.get(port)).orElse(assignedHttpPort);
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

    boolean attached =
        configureTarget(
            serviceConfiguration.getTarget(),
            serviceConfiguration.getBaseUrl(),
            serviceConfiguration.getManagementUrl(),
            "springboot");
    if (!attached) {
      assignPorts();
      configureSpringProfiles();
    }
  }

  @Override
  protected void validateAttachedService() {
    requireSuccess(get("/health", true, false), "Existing service health check");

    String expectedArtifact = serviceConfiguration.getExpectedArtifact();
    String expectedVersion = serviceConfiguration.getExpectedVersion();
    if (isBlank(expectedArtifact) && isBlank(expectedVersion)) {
      return;
    }

    String versionPath = serviceConfiguration.getVersionPath();
    if (versionPath == null || !versionPath.startsWith("/")) {
      throw new IllegalArgumentException(
          "springboot.version-path must be absolute when build identity is configured");
    }

    HttpResponse<String> response =
        requireSuccess(get(versionPath, false, false), "Existing service version check");
    try {
      var build = JsonUtils.getObjectMapper().readTree(response.body()).path("build");
      validateBuildValue("artifact", expectedArtifact, build.path("artifact").asString());
      validateBuildValue("version", expectedVersion, build.path("version").asString());
    } catch (JacksonException exception) {
      throw new LocalServiceProbeException(
          "Could not parse existing service version response", exception);
    }
  }

  @Override
  protected void configureCommand(List<String> command) {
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

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  private static void validateBuildValue(String field, String expected, String actual) {
    if (!isBlank(expected) && !expected.equals(actual)) {
      throw new LocalServiceProbeException(
          "Expected service " + field + " " + expected + " but found " + actual);
    }
  }

  private void assignPorts() {
    assignedHttpPort = getOrAssignPortByProperty(SERVER_PORT_PROPERTY);
    addArguments(SERVICE_ARGUMENTS, "--" + SERVER_PORT_PROPERTY + "=" + assignedHttpPort);
    assignedCustomPorts = assignCustomPorts();
  }

  protected Map<Integer, Integer> assignCustomPorts() {
    Map<Integer, Integer> customPorts = new HashMap<>();
    int assignedManagementPort = getOrAssignPortByProperty(MANAGEMENT_PORT_PROPERTY);
    addArguments(JVM_ARGUMENTS, "-D" + MANAGEMENT_PORT_PROPERTY + "=" + assignedManagementPort);
    customPorts.put(MANAGEMENT_PORT, assignedManagementPort);
    return customPorts;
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
