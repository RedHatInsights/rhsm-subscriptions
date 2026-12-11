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
import org.project_kessel.api.auth.OAuth2AuthRequest;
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
  SwatchKesselApi kesselApi() {
    String endpoint = properties.resolvedEndpoint();
    boolean insecure = properties.insecure();
    long timeoutMs = properties.timeoutMs();

    OAuth2ClientCredentials oauth2Credentials = initializeOAuth2Credentials();
    OAuth2AuthRequest rbacAuth =
        oauth2Credentials == null ? null : new OAuth2AuthRequest(oauth2Credentials);
    KesselMetricsRecorder metricsRecorder = new KesselMicrometerRecorder(meterRegistry);
    SwatchKesselApi client =
        new SwatchKesselApi(
            clientConfig(endpoint, insecure, timeoutMs, oauth2Credentials),
            new KesselWorkspaceResolver(properties.rbacBaseEndpoint(), rbacAuth),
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
          "OAuth2 credentials not configured; Kessel gRPC will use TLS only, RBAC workspace"
              + " fetches will be unauthenticated");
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
          "Failed to initialize OAuth2 credentials; Kessel gRPC will use TLS only, workspace"
              + " lookups will be unauthenticated",
          e);
      return null;
    }
  }

  private KesselClientConfig clientConfig(
      String endpoint, boolean insecure, long timeoutMs, OAuth2ClientCredentials credentials) {
    return KesselClientConfig.builder()
        .name("kessel")
        .uri(endpoint)
        .authenticated(!insecure && credentials != null)
        .readTimeout(Duration.ofMillis(timeoutMs))
        .insecure(insecure)
        .timeoutMs(timeoutMs)
        .build();
  }
}
