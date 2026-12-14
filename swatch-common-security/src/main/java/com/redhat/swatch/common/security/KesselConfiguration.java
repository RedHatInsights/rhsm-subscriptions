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
import com.redhat.swatch.clients.rbac.SwatchRbacApi;
import com.redhat.swatch.kessel.KesselClientConfig;
import com.redhat.swatch.kessel.KesselMetricsRecorder;
import com.redhat.swatch.kessel.KesselWorkspaceResolver;
import com.redhat.swatch.kessel.SwatchKesselApi;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Disposes;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.project_kessel.api.auth.ClientConfigAuth;
import org.project_kessel.api.auth.OAuth2ClientCredentials;
import org.project_kessel.api.auth.OIDCDiscovery;

@Slf4j
@ApplicationScoped
public class KesselConfiguration {

  @Inject KesselProperties properties;
  @Inject OidcProperties oidcProperties;
  @Inject MeterRegistry meterRegistry;

  @Produces
  @Singleton
  SwatchKesselApi kesselApi(SwatchRbacApi rbacApi, TokenProvider tokenProvider) {
    String endpoint = properties.resolvedEndpoint();
    boolean authenticated = properties.authenticated();
    long timeoutMs = properties.timeoutMs();

    OAuth2ClientCredentials oauth2Credentials = initializeOAuth2Credentials();
    KesselMetricsRecorder metricsRecorder = new KesselMicrometerRecorder(meterRegistry);
    SwatchKesselApi client =
        new SwatchKesselApi(
            clientConfig(endpoint, authenticated, timeoutMs, properties),
            new KesselWorkspaceResolver(rbacApi.getConfig(), tokenProvider),
            metricsRecorder,
            oauth2Credentials);
    client.init();
    return client;
  }

  void kesselApiShutdown(@Disposes SwatchKesselApi client) {
    client.shutdown();
  }

  @Produces
  @ApplicationScoped
  KesselAuthorizationService kesselAuthorizationService(SwatchKesselApi kesselApi) {
    return new KesselAuthorizationService(kesselApi);
  }

  private OAuth2ClientCredentials initializeOAuth2Credentials() {
    var issuerUrl = oidcProperties.issuer().filter(s -> !s.isBlank());
    var clientId = oidcProperties.clientId().filter(s -> !s.isBlank());
    var clientSecret = oidcProperties.clientSecret().filter(s -> !s.isBlank());
    if (issuerUrl.isEmpty() || clientId.isEmpty() || clientSecret.isEmpty()) {
      log.info(
          "OIDC credentials unavailable; authenticated Kessel gRPC calls will fail closed, while"
              + " workspace lookups continue to use their separate token-provider configuration");
      return null;
    }
    try {
      var discovery = OIDCDiscovery.fetchOIDCDiscovery(issuerUrl.get());
      var credentials =
          new OAuth2ClientCredentials(
              new ClientConfigAuth(clientId.get(), clientSecret.get(), discovery.tokenEndpoint()));
      log.info("OAuth2 credentials initialized for Kessel gRPC and RBAC workspace lookups");
      return credentials;
    } catch (Exception e) {
      log.warn(
          "Failed to initialize OIDC credentials; authenticated Kessel gRPC calls will fail closed"
              + " and workspace lookups will use their separate token-provider configuration",
          e);
      return null;
    }
  }

  private KesselClientConfig clientConfig(
      String endpoint, boolean authenticated, long timeoutMs, KesselProperties properties) {
    char[] trustStorePassword =
        properties.trustStorePassword().map(String::toCharArray).orElse(null);
    return KesselClientConfig.builder()
        .name("kessel")
        .uri(endpoint)
        .authenticated(authenticated)
        .readTimeout(Duration.ofMillis(timeoutMs))
        .trustStorePath(properties.trustStorePath().orElse(null))
        .trustStorePassword(trustStorePassword)
        .trustStoreType(properties.trustStoreType().orElse(null))
        .timeoutMs(timeoutMs)
        .build();
  }
}
