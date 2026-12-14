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
package org.candlepin.subscriptions.security;

import com.redhat.swatch.clients.TokenProvider;
import com.redhat.swatch.clients.rbac.RbacClientConfig;
import com.redhat.swatch.kessel.KesselClientConfig;
import com.redhat.swatch.kessel.KesselMetricsRecorder;
import com.redhat.swatch.kessel.KesselWorkspaceResolver;
import com.redhat.swatch.kessel.SwatchKesselApi;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.candlepin.subscriptions.rbac.KesselProperties;
import org.candlepin.subscriptions.rbac.RbacApiClientConfiguration;
import org.project_kessel.api.auth.ClientConfigAuth;
import org.project_kessel.api.auth.OAuth2ClientCredentials;
import org.project_kessel.api.auth.OIDCDiscovery;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
public class KesselConfiguration {

  public static final String KESSEL_API_CLIENT = "kesselServiceClientConfig";
  public static final String KESSEL_API_QUALIFIER = "kesselApiProperties";

  @Bean(name = KESSEL_API_QUALIFIER)
  @ConfigurationProperties(prefix = "rhsm-subscriptions.kessel")
  public KesselProperties kesselProperties() {
    return new KesselProperties();
  }

  @Bean(name = KESSEL_API_CLIENT)
  KesselClientConfig kesselServiceConfig(
      @Qualifier(KESSEL_API_QUALIFIER) KesselProperties properties) {
    return KesselClientConfig.builder()
        .name("kessel")
        .uri(properties.resolvedEndpoint())
        .authenticated(properties.isAuthenticated())
        .readTimeout(Duration.ofMillis(properties.getTimeoutMs()))
        .trustStorePath(properties.getTruststore())
        .trustStorePassword(
            properties.getTruststorePassword() == null
                ? null
                : properties.getTruststorePassword().toCharArray())
        .trustStoreType(properties.getTruststoreType())
        .timeoutMs(properties.getTimeoutMs())
        .build();
  }

  /**
   * @return shared OIDC client-credentials wiring for service-to-service Bearer auth.
   */
  @Bean
  public OAuth2ClientCredentials oauth2ClientCredentials(OidcProperties props) {
    var issuerUrl = props.getIssuer();
    var clientId = props.getClientId();
    var clientSecret = props.getClientSecret();
    if (issuerUrl == null
        || issuerUrl.isBlank()
        || clientId == null
        || clientId.isBlank()
        || clientSecret == null
        || clientSecret.isBlank()) {
      log.info(
          "OAuth2 client credentials not configured; authenticated S2S calls and Kessel gRPC OAuth"
              + " will be unavailable");
      return null;
    }
    try {
      var discovery = OIDCDiscovery.fetchOIDCDiscovery(issuerUrl);
      var credentials =
          new OAuth2ClientCredentials(
              new ClientConfigAuth(clientId, clientSecret, discovery.tokenEndpoint()));
      log.info(
          "OAuth2 client credentials initialized (OIDC issuer); shared by export-service, RBAC, and"
              + " Kessel gRPC");
      return credentials;
    } catch (Exception e) {
      log.warn(
          "Failed to initialize OAuth2 client credentials; authenticated S2S calls and Kessel gRPC"
              + " OAuth will be unavailable",
          e);
      return null;
    }
  }

  @Bean(initMethod = "init", destroyMethod = "shutdown")
  public SwatchKesselApi kesselAuthorizationClient(
      MeterRegistry meterRegistry,
      @Qualifier(KESSEL_API_CLIENT) KesselClientConfig clientConfig,
      Optional<OAuth2ClientCredentials> oauth2Credentials,
      @Qualifier(RbacApiClientConfiguration.RBAC_API_CLIENT) RbacClientConfig rbacClientConfig,
      TokenProvider tokenProvider) {
    KesselMetricsRecorder metricsRecorder = new KesselMicrometerRecorder(meterRegistry);
    return new SwatchKesselApi(
        clientConfig,
        new KesselWorkspaceResolver(rbacClientConfig, tokenProvider),
        metricsRecorder,
        oauth2Credentials.orElse(null));
  }
}
