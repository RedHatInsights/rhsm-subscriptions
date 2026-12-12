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

import com.redhat.swatch.clients.TokenProvider;
import com.redhat.swatch.clients.rbac.RbacClientConfig;
import com.redhat.swatch.clients.rbac.RbacService;
import com.redhat.swatch.clients.rbac.SwatchRbacApi;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import java.time.Duration;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class RbacClientConfiguration {

  public static final String RBAC_SERVICE = "rbac-service";

  @ConfigProperty(name = "RBAC_ENDPOINT")
  String endpoint;

  @ConfigProperty(name = "RBAC_READ_TIMEOUT", defaultValue = "120s")
  Duration readTimeout;

  @ConfigProperty(name = "RBAC_MAX_CONNECTIONS", defaultValue = "100")
  int maxConnections;

  @ConfigProperty(name = "RBAC_AUTHENTICATED")
  Optional<String> authenticated;

  @ConfigProperty(name = "RBAC_TRUST_STORE_PATH")
  Optional<String> trustStorePath;

  @ConfigProperty(name = "RBAC_TRUST_STORE_PASSWORD")
  Optional<String> trustStorePassword;

  @ConfigProperty(name = "RBAC_TRUST_STORE_TYPE")
  Optional<String> trustStoreType;

  @Produces
  @ApplicationScoped
  SwatchRbacApi rbacApi(TokenProvider tokenProvider) {
    RbacClientConfig config =
        RbacClientConfig.builder()
            .name(RBAC_SERVICE)
            .uri(endpoint)
            .authenticated(parseAuthenticated(authenticated.orElse(null)))
            .trustStorePath(trustStorePath.orElse(null))
            .trustStorePassword(trustStorePassword.map(String::toCharArray).orElse(null))
            .trustStoreType(trustStoreType.orElse(null))
            .readTimeout(readTimeout)
            .maxConnections(maxConnections)
            .build();
    return new SwatchRbacApi(config, tokenProvider);
  }

  @Produces
  @ApplicationScoped
  RbacService rbacService(SwatchRbacApi rbacApi) {
    return new RbacService(rbacApi);
  }

  private static Boolean parseAuthenticated(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    return Boolean.parseBoolean(raw.trim());
  }
}
