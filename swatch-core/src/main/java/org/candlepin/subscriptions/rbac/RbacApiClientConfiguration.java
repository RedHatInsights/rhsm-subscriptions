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

import com.redhat.swatch.clients.TokenProvider;
import com.redhat.swatch.clients.rbac.RbacClientConfig;
import org.candlepin.subscriptions.http.ResourcePath;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Spring configuration for the shared RBAC service client. */
@Configuration
public class RbacApiClientConfiguration {

  public static final String RBAC_API_CLIENT = "rbacServiceClientConfig";
  public static final String RBAC_API_QUALIFIER = "rbacApiProperties";

  @Bean(name = RBAC_API_QUALIFIER)
  @ConfigurationProperties(prefix = "rhsm-subscriptions.rbac-service")
  public RbacProperties rbacServiceConnectionProperties() {
    return new RbacProperties();
  }

  @Bean(name = RBAC_API_CLIENT)
  RbacClientConfig rbacServiceConfig(@Qualifier(RBAC_API_QUALIFIER) RbacProperties properties) {
    return RbacClientConfig.builder()
        .name("rbac-service")
        .psk(properties.getPsk())
        .uri(properties.getUrl())
        .authenticated(properties.getAuthenticated())
        .trustStorePath(ResourcePath.from(properties.getTruststore()))
        .trustStorePassword(toPasswordChars(properties.getTruststorePassword()))
        .trustStoreType(properties.getTruststoreType())
        .maxConnections(properties.getMaxConnections())
        .connectionTtl(properties.getConnectionTtl())
        .build();
  }

  private static char[] toPasswordChars(char[] password) {
    return password == null || password.length == 0 ? new char[0] : password;
  }

  @Bean
  public RbacApiClientFactory rbacApiClientFactory(
      @Qualifier(RBAC_API_CLIENT) RbacClientConfig clientConfig, TokenProvider tokenProvider) {
    return new RbacApiClientFactory(clientConfig, tokenProvider);
  }
}
