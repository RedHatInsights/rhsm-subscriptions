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
package org.candlepin.subscriptions.clowder;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.context.support.StandardServletEnvironment;

@ContextConfiguration
class ClowderJsonPropertySourceTest {
  public static final String TEST_CLOWDER_CONFIG_JSON = "classpath:/test-clowder-config.json";

  private final ConfigurableEnvironment environment = new StandardEnvironment();
  private final DeferredLogFactory logFactory = Supplier::get;

  private ClowderJson jsonFromResource(String location) throws IOException {
    var s = new DefaultResourceLoader().getResource(location).getInputStream();
    return new ClowderJson(s, new ObjectMapper());
  }

  @Test
  void testAddToEnvironmentOrdering() throws Exception {
    MapPropertySource jndi =
        getPropertySource(StandardServletEnvironment.JNDI_PROPERTY_SOURCE_NAME, "jndi");
    environment.getPropertySources().addFirst(jndi);

    MapPropertySource servlet =
        getPropertySource(
            StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME, "servlet");
    environment.getPropertySources().addFirst(servlet);

    MapPropertySource custom = getPropertySource("custom", "custom");
    environment.getPropertySources().addFirst(custom);

    var clowder = new ClowderJsonPropertySource(jsonFromResource(TEST_CLOWDER_CONFIG_JSON));
    clowder.addToEnvironment(environment, logFactory.getLog(ClowderJsonPropertySource.class));

    PropertySource<?> json =
        environment.getPropertySources().get(ClowderJsonPropertySource.PROPERTY_SOURCE_NAME);

    // The "custom" property source should supersede the Clowder source in precedence.
    assertEquals("custom", environment.getProperty("clowder.database.name"));
    // Using containsInRelativeOrder because there's actually an Inlined Test Properties source
    // at index zero because of the addClowderJson method
    assertThat(
        environment.getPropertySources(),
        Matchers.containsInRelativeOrder(custom, json, servlet, jndi));
  }

  @Test
  void propertySourceShouldBeOrderedBeforeJndiPropertySource() throws Exception {
    testServletPropertySource(StandardServletEnvironment.JNDI_PROPERTY_SOURCE_NAME);
  }

  @Test
  void propertySourceShouldBeOrderedBeforeServletContextPropertySource() throws Exception {
    testServletPropertySource(StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME);
  }

  @Test
  void propertySourceShouldBeOrderedBeforeServletConfigPropertySource() throws Exception {
    testServletPropertySource(StandardServletEnvironment.SERVLET_CONFIG_PROPERTY_SOURCE_NAME);
  }

  @Test
  void testKafkaBrokersPropertyWhenNoBrokersConfiguration() throws Exception {
    var source =
        new ClowderJsonPropertySource(
            jsonFromResource("classpath:/test-clowder-config-without-brokers.json"));
    var result = source.getProperty("clowder.kafka.brokers");
    assertNull(result);
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "clowder.kafka.brokers|env-rhsm-kafka.rhsm.svc:29092,env-rhsm-kafka-secondary.rhsm.svc:29093",
        "clowder.kafka.brokers.sasl.securityProtocol|SASL_SSL",
        "clowder.kafka.brokers.sasl.mechanism|PLAIN",
        "clowder.kafka.brokers.sasl.jaas.config|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"john\" password=\"doe\";",
        "clowder.kafka.brokers.cacert|Dummy value",
        "clowder.kafka.brokers.cacert.type|PEM",
        "clowder.endpoints.rhsm-clowdapp-service.url|http://rhsm-clowdapp-service.rhsm.svc:8000",
        "clowder.endpoints.rhsm-clowdapp-service.hostname|rhsm-clowdapp-service.rhsm.svc",
        "clowder.endpoints.index-service.url|https://index.rhsm.svc:8800",
        "clowder.endpoints.index-service.trust-store-path|file:/.*/truststore.*.trust",
        "clowder.endpoints.index-service.trust-store-password|.+",
        "clowder.endpoints.index-service.trust-store-type|PKCS12",
        "clowder.privateEndpoints.export-service-service.url|http://export-service-service.svc:10000",
        "clowder.dependencyEndpoints.v2.rbac.service.uri|https://rbac.remote.example:443/base",
        "clowder.dependencyEndpoints.v2.rbac.service.authenticated|true",
        "clowder.privateDependencyEndpoints.v2.export-service.service.uri|https://export-service.remote.example:443",
        "clowder.privateDependencyEndpoints.v2.export-service.service.authenticated|true",
        "clowder.privateDependencyEndpoints.v2.export-service.service.trust-store-path|file:/.*/truststore.*.trust",
        "clowder.privateDependencyEndpoints.v2.export-service.service.trust-store-password|.+",
        "clowder.privateDependencyEndpoints.v2.export-service.service.trust-store-type|PKCS12",
        "clowder.kafka.topics.\"platform.rhsm-subscriptions.tally\".name|platform.rhsm-subscriptions.tally-env-rhsm-rhsm",
        "clowder.kafka.topics.platform.rhsm-subscriptions.tasks.name|platform.rhsm-subscriptions.tasks-env-rhsm-rhsm"
      },
      delimiter = '|')
  void testCustomLogicInProperties(String property, String expectedValue) throws Exception {
    var source = new ClowderJsonPropertySource(jsonFromResource(TEST_CLOWDER_CONFIG_JSON));
    var result = source.getProperty(property);
    assertTrue(
        Pattern.matches(expectedValue, (String) result),
        String.format(
            "Actual value was '%s' and expected expression is '%s'", result, expectedValue));
  }

  @Test
  void testMissingEndpointReturnsNull() throws Exception {
    var source = new ClowderJsonPropertySource(jsonFromResource(TEST_CLOWDER_CONFIG_JSON));
    var result = source.getProperty("clowder.endpoints.swatch-contracts-service.url");
    assertNull(result);
  }

  @Test
  void testMissingDependencyEndpointReturnsNull() throws Exception {
    var source = new ClowderJsonPropertySource(jsonFromResource(TEST_CLOWDER_CONFIG_JSON));
    assertNull(source.getProperty("clowder.privateDependencyEndpoints.v2.missing-app.service.uri"));
    assertNull(source.getProperty("clowder.dependencyEndpoints.v2.rbac.service.trust-store-path"));
  }

  @Test
  void v2EndpointExpressionFallsBackToV1WhenV2IsAbsent() throws Exception {
    String json =
        """
        {
          "endpoints": [
            {
              "app": "rbac",
              "hostname": "rbac-service.namespace.svc",
              "name": "service",
              "port": 8000,
              "tlsPort": 0
            }
          ]
        }
        """;
    var source =
        new ClowderJsonPropertySource(
            new ClowderJson(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                new ObjectMapper()));
    var propertySources = new MutablePropertySources();
    propertySources.addFirst(source);
    var resolver = new PropertySourcesPropertyResolver(propertySources);

    assertEquals(
        "http://rbac-service.namespace.svc:8000",
        resolver.resolveRequiredPlaceholders(
            "${clowder.dependencyEndpoints.v2.rbac.service.uri:"
                + "${clowder.endpoints.rbac-service.url}}"));
  }

  @Test
  void kesselEndpointFallbackUsesV1UrlAndTlsPort() throws Exception {
    String json =
        """
        {
          "endpoints": [
            {
              "app": "kessel-inventory",
              "hostname": "kessel.namespace.svc",
              "name": "api",
              "port": 8000,
              "tlsPort": 8443
            }
          ]
        }
        """;
    var source =
        new ClowderJsonPropertySource(
            new ClowderJson(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                new ObjectMapper()));
    var propertySources = new MutablePropertySources();
    propertySources.addFirst(source);
    var resolver = new PropertySourcesPropertyResolver(propertySources);

    assertEquals(
        "https://kessel.namespace.svc:8443",
        resolver.resolveRequiredPlaceholders(
            "${clowder.dependencyEndpoints.v2.kessel-inventory.api.uri:"
                + "${clowder.endpoints.kessel-inventory-api.url}}"));
  }

  @Test
  void sharedSpringRbacConfigFallsBackToV1Endpoint() throws IOException {
    Map<String, Object> clowderProperties =
        Map.of("clowder.endpoints.rbac-service.url", "http://rbac-v1.example");

    assertEquals(
        "http://rbac-v1.example",
        resolveCommonProperty("rhsm-subscriptions.rbac-service.url", clowderProperties));
  }

  @Test
  void sharedSpringRbacConfigPrefersV2Endpoint() throws IOException {
    Map<String, Object> clowderProperties =
        Map.of(
            "clowder.endpoints.rbac-service.url",
            "http://rbac-v1.example",
            "clowder.dependencyEndpoints.v2.rbac.service.uri",
            "https://rbac-v2.example");

    assertEquals(
        "https://rbac-v2.example",
        resolveCommonProperty("rhsm-subscriptions.rbac-service.url", clowderProperties));
  }

  @Test
  void sharedSpringRbacConfigDoesNotInventAnEndpoint() {
    assertThrows(
        IllegalArgumentException.class,
        () -> resolveCommonProperty("rhsm-subscriptions.rbac-service.url", Map.of()));
  }

  private String resolveCommonProperty(String propertyKey, Map<String, Object> clowderProperties)
      throws IOException {
    var propertySources = new MutablePropertySources();
    propertySources.addFirst(new MapPropertySource("clowder", clowderProperties));
    var commonConfiguration =
        new YamlPropertySourceLoader()
            .load(
                "swatch-core",
                new DefaultResourceLoader().getResource("classpath:swatch-core/application.yaml"))
            .get(0);
    propertySources.addLast(commonConfiguration);
    return new PropertySourcesPropertyResolver(propertySources)
        .resolveRequiredPlaceholders("${" + propertyKey + "}");
  }

  @Test
  void testPrivateEndpointTlsWithoutTlsCaPathReturnsNullTruststore() throws Exception {
    String json =
        """
        {
          "privateEndpoints": [
            {
              "app": "export-service",
              "hostname": "export-service.svc",
              "name": "service",
              "port": 10000,
              "tlsPort": 10443
            }
          ]
        }
        """;
    var source =
        new ClowderJsonPropertySource(
            new ClowderJson(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                new ObjectMapper()));
    assertEquals(
        "https://export-service.svc:10443",
        source.getProperty("clowder.privateEndpoints.export-service-service.url"));
    assertNull(
        source.getProperty("clowder.privateEndpoints.export-service-service.trust-store-path"));
    assertNull(
        source.getProperty("clowder.privateEndpoints.export-service-service.trust-store-password"));
    assertNull(
        source.getProperty("clowder.privateEndpoints.export-service-service.trust-store-type"));
  }

  @Test
  void testDependencyEndpointWithoutAuthenticatedFailsClosed() throws Exception {
    String json =
        """
        {
          "privateDependencyEndpoints": {
            "v2": {
              "export-service": {
                "service": {
                  "uri": "https://export.example:443"
                }
              }
            }
          }
        }
        """;
    var source =
        new ClowderJsonPropertySource(
            new ClowderJson(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                new ObjectMapper()));
    assertThrows(
        IllegalStateException.class,
        () ->
            source.getProperty("clowder.privateDependencyEndpoints.v2.export-service.service.uri"));
  }

  @Test
  void testDependencyEndpointInvalidPathFails() throws Exception {
    var source = new ClowderJsonPropertySource(jsonFromResource(TEST_CLOWDER_CONFIG_JSON));
    assertThrows(
        IllegalArgumentException.class,
        () -> source.getProperty("clowder.privateDependencyEndpoints.v2.export-service.uri"));
    assertThrows(
        IllegalArgumentException.class,
        () -> source.getProperty("clowder.privateDependencyEndpoints.export-service.service.uri"));
  }

  private void testServletPropertySource(String servletContextPropertySourceName) throws Exception {
    environment
        .getPropertySources()
        .addFirst(getPropertySource(servletContextPropertySourceName, "servlet"));

    var clowder = new ClowderJsonPropertySource(jsonFromResource(TEST_CLOWDER_CONFIG_JSON));
    clowder.addToEnvironment(environment, logFactory.getLog(ClowderJsonPropertySource.class));

    assertEquals("swatch-database-db", environment.getProperty("clowder.database.name"));
  }

  private MapPropertySource getPropertySource(String name, String value) {
    return new MapPropertySource(name, Collections.singletonMap("clowder.database.name", value));
  }
}
