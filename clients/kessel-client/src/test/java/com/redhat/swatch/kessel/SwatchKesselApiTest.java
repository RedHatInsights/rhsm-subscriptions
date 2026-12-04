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
package com.redhat.swatch.kessel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class SwatchKesselApiTest {

  @Test
  void exposesTheEffectiveClientConfig() {
    var api =
        new SwatchKesselApi(
            KesselClientConfig.builder()
                .name("kessel")
                .uri("localhost:9000")
                .authenticated(false)
                .readTimeout(Duration.ofSeconds(5))
                .insecure(true)
                .timeoutMs(5000)
                .build(),
            orgId -> "default",
            KesselMetricsRecorder.NOOP,
            null);

    assertEquals("localhost:9000", api.getConfig().getUri());
    assertEquals("kessel", api.name());
    assertEquals("localhost:9000", api.describe().get("uri"));
  }
}
