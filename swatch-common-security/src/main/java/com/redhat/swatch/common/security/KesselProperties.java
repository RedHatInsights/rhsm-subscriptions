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

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.net.URI;
import java.util.Optional;

@ConfigMapping(prefix = "swatch.kessel")
public interface KesselProperties {

  int GRPC_PORT = 9000;

  @WithDefault("localhost:9000")
  String endpoint();

  @WithDefault("false")
  boolean authenticated();

  @WithDefault("9000")
  int grpcPort();

  @WithDefault("5000")
  long timeoutMs();

  Optional<String> trustStorePath();

  Optional<String> trustStorePassword();

  Optional<String> trustStoreType();

  default String resolvedEndpoint() {
    var ep = endpoint();
    if (!ep.contains("://")) {
      return ep;
    }
    var uri = URI.create(ep);
    var host = uri.getHost();
    if (host == null) {
      throw new IllegalArgumentException("Cannot resolve hostname from Kessel endpoint: " + ep);
    }
    String scheme = uri.getScheme();
    if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
      throw new IllegalArgumentException("Unsupported Kessel endpoint scheme: " + scheme);
    }
    // Use the raw URI port for authenticated gRPC; plaintext keeps grpcPort.
    int port = grpcPort();
    if (authenticated() && uri.getPort() > 0) {
      port = uri.getPort();
    }
    return host + ":" + port;
  }
}
