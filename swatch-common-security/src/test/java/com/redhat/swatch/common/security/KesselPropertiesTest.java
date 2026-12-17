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
package com.redhat.swatch.common.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class KesselPropertiesTest {

  @Test
  void resolvedEndpointPassesThroughSchemelessValues() {
    var props = withEndpoint("localhost:9000");
    assertEquals("localhost:9000", props.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointPassesThroughSchemelessHostPort() {
    var props = withEndpoint("kessel-v1.example:9000");
    assertEquals("kessel-v1.example:9000", props.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointUsesV1HttpFallbackHostWhenV2UriIsUnavailable() {
    var props = withEndpoint("http://kessel-v1.example:8000");
    assertEquals("kessel-v1.example:" + KesselProperties.GRPC_PORT, props.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointUsesConfiguredGrpcPortForUnauthenticatedV2Uri() {
    var props = withEndpoint("https://kessel-v2.example:443");
    assertEquals("kessel-v2.example:" + KesselProperties.GRPC_PORT, props.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointUsesClowderUriPortWhenAuthenticated() {
    var props = withEndpoint("https://kessel-v2.example:443", true);
    assertEquals("kessel-v2.example:443", props.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointUsesConfiguredGrpcPort() {
    var props = withEndpoint("https://kessel-v2.example:443", 9001);
    assertEquals("kessel-v2.example:9001", props.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointThrowsOnMalformedUrl() {
    var props = withEndpoint("http://:8000");
    assertThrows(IllegalArgumentException.class, props::resolvedEndpoint);
  }

  private static KesselProperties withEndpoint(String endpoint) {
    return withEndpoint(endpoint, KesselProperties.GRPC_PORT, false);
  }

  private static KesselProperties withEndpoint(String endpoint, int grpcPort) {
    return withEndpoint(endpoint, grpcPort, false);
  }

  private static KesselProperties withEndpoint(String endpoint, boolean authenticated) {
    return withEndpoint(endpoint, KesselProperties.GRPC_PORT, authenticated);
  }

  private static KesselProperties withEndpoint(
      String endpoint, int grpcPort, boolean authenticated) {
    return new KesselProperties() {
      @Override
      public String endpoint() {
        return endpoint;
      }

      @Override
      public boolean authenticated() {
        return authenticated;
      }

      @Override
      public int grpcPort() {
        return grpcPort;
      }

      @Override
      public long timeoutMs() {
        return 5000;
      }

      @Override
      public Optional<String> trustStorePath() {
        return Optional.empty();
      }

      @Override
      public Optional<String> trustStorePassword() {
        return Optional.empty();
      }

      @Override
      public Optional<String> trustStoreType() {
        return Optional.empty();
      }
    };
  }
}
