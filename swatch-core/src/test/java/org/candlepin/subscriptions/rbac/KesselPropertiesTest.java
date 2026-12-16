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
package org.candlepin.subscriptions.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class KesselPropertiesTest {

  @Test
  void resolvedEndpointUsesConfiguredGrpcPortWhenUnauthenticated() {
    var properties = new KesselProperties();
    properties.setEndpoint("https://kessel-v2.example:443");
    properties.setGrpcPort(9001);

    assertEquals("kessel-v2.example:9001", properties.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointUsesClowderUriPortWhenAuthenticated() {
    var properties = new KesselProperties();
    properties.setEndpoint("https://kessel-v2.example:443");
    properties.setAuthenticated(true);
    properties.setGrpcPort(9000);

    assertEquals("kessel-v2.example:443", properties.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointPassesThroughV1HostAndPortFallback() {
    var properties = new KesselProperties();
    properties.setEndpoint("kessel-v1.example:9000");

    assertEquals("kessel-v1.example:9000", properties.resolvedEndpoint());
  }

  @Test
  void resolvedEndpointRejectsUnsupportedScheme() {
    var properties = new KesselProperties();
    properties.setEndpoint("grpc://kessel-v2.example:9000");

    assertThrows(IllegalArgumentException.class, properties::resolvedEndpoint);
  }
}
