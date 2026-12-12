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
package com.redhat.swatch.clients.rbac;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.redhat.swatch.clients.ClientInfo;
import com.redhat.swatch.clients.TokenProvider;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SwatchRbacApiTest {

  private static final String TOKEN = "test-token";
  private static final String STORE_PASSWORD = "password";
  private static final TokenProvider TOKENS = () -> TOKEN;

  private WireMockServer server;

  @BeforeEach
  void setup() {
    server =
        new WireMockServer(
            wireMockConfig()
                .dynamicPort()
                .dynamicHttpsPort()
                .keystorePath(tlsResource("server.jks"))
                .keystorePassword(STORE_PASSWORD));
    server.start();
  }

  @AfterEach
  void tearDown() {
    server.stop();
  }

  @Test
  void exposesClientInfo() {
    SwatchRbacApi client = givenClient(false, TOKENS);

    assertInstanceOf(ClientInfo.class, client);
    assertEquals("rbac-service", client.name());
    assertEquals(server.baseUrl(), client.describe().get("uri"));
    assertEquals(false, client.describe().get("authenticated"));
  }

  @Test
  void authenticatedTrueSendsBearer() throws Exception {
    server.stubFor(get(urlPathEqualTo("/api/rbac/v1/access/")).willReturn(okJson("{\"data\":[]}")));
    SwatchRbacApi client = givenClient(true, TOKENS);

    assertEquals(List.of(), client.getCurrentUserAccess("subscriptions"));

    server.verify(
        getRequestedFor(urlPathEqualTo("/api/rbac/v1/access/"))
            .withQueryParam("application", equalTo("subscriptions"))
            .withHeader("Authorization", equalTo("Bearer " + TOKEN)));
  }

  @Test
  void authenticatedFalseOmitsBearer() throws Exception {
    server.stubFor(get(urlPathEqualTo("/api/rbac/v1/access/")).willReturn(okJson("{\"data\":[]}")));
    SwatchRbacApi client = givenClient(false, TOKENS);

    assertEquals(List.of(), client.getCurrentUserAccess("subscriptions"));

    server.verify(
        getRequestedFor(urlPathEqualTo("/api/rbac/v1/access/"))
            .withQueryParam("application", equalTo("subscriptions"))
            .withHeader("Authorization", absent()));
  }

  @Test
  void preservesEndpointPathPrefix() throws Exception {
    String accessPath = "/base/api/rbac/v1/access/";
    server.stubFor(get(urlPathEqualTo(accessPath)).willReturn(okJson("{\"data\":[]}")));
    SwatchRbacApi client = givenClient(false, TOKENS, server.baseUrl() + "/base");

    assertEquals(List.of(), client.getCurrentUserAccess("subscriptions"));

    server.verify(
        getRequestedFor(urlPathEqualTo(accessPath))
            .withQueryParam("application", equalTo("subscriptions")));
  }

  @Test
  void authenticatedTrueTokenFailureDoesNotCallRbac() {
    TokenProvider failing =
        () -> {
          throw new IllegalStateException("token unavailable");
        };
    SwatchRbacApi client = givenClient(true, failing);

    RbacApiException exception =
        assertThrows(RbacApiException.class, () -> client.getCurrentUserAccess("subscriptions"));
    assertEquals("Unable to get current access.", exception.getMessage());
    assertNotNull(exception.getCause());
    server.verify(0, getRequestedFor(urlPathEqualTo("/api/rbac/v1/access/")));
  }

  private SwatchRbacApi givenClient(Boolean authenticated, TokenProvider tokens) {
    String endpoint = authenticated ? httpsBaseUrl() : server.baseUrl();
    return givenClient(authenticated, tokens, endpoint);
  }

  private SwatchRbacApi givenClient(Boolean authenticated, TokenProvider tokens, String endpoint) {
    RbacClientConfig config =
        RbacClientConfig.builder()
            .name("rbac-service")
            .psk("placeholder")
            .uri(endpoint)
            .authenticated(authenticated)
            .trustStorePath(tlsResource("test-ca.jks"))
            .trustStorePassword(STORE_PASSWORD.toCharArray())
            .trustStoreType("JKS")
            .build();
    return new SwatchRbacApi(config, tokens);
  }

  private String httpsBaseUrl() {
    return "https://localhost:" + server.httpsPort();
  }

  private static String tlsResource(String fileName) {
    URL resource = SwatchRbacApiTest.class.getResource("/tls/" + fileName);
    if (resource == null) {
      throw new IllegalStateException("Missing rbac-client TLS test resource: " + fileName);
    }
    try {
      return Path.of(resource.toURI()).toString();
    } catch (URISyntaxException e) {
      throw new IllegalStateException("Invalid rbac-client TLS test resource URI: " + fileName, e);
    }
  }
}
