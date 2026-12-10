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
package com.redhat.swatch.clients;

import static com.redhat.swatch.clients.utils.ClientUtils.buildTrustManagers;
import static com.redhat.swatch.clients.utils.ClientUtils.requireHttpsEndpoint;

import jakarta.ws.rs.client.Client;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import lombok.extern.slf4j.Slf4j;
import org.jboss.resteasy.client.jaxrs.ResteasyClientBuilder;

/**
 * Lazy client holder for a {@link ClientConfig}. Builds a typed client via a service-specific
 * factory; builds optional RESTEasy HTTP clients from truststore settings on the config.
 *
 * @param <CLIENT> generated (or hand-written) API client type
 */
@Slf4j
public class ClientProxy<CLIENT> {

  private final ClientConfig config;
  private final Function<ClientConfig, CLIENT> clientFactory;
  private volatile CLIENT client;

  public ClientProxy(ClientConfig config, Function<ClientConfig, CLIENT> clientFactory) {
    this.config = Objects.requireNonNull(config, "config");
    this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory");
  }

  public ClientConfig config() {
    return config;
  }

  /** Runs {@code call} against the configured endpoint. */
  public void invoke(Call<? super CLIENT> call) throws Exception {
    call.run(client());
  }

  /** Returns the cached client, creating one on first use. */
  public CLIENT client() {
    CLIENT existing = client;
    if (existing != null) {
      return existing;
    }
    synchronized (this) {
      if (client == null) {
        if (!config.hasUri()) {
          throw new IllegalStateException(
              "Client '%s' endpoint URI is not configured".formatted(config.getName()));
        }
        log.info(
            "Building {} client authenticated={}", config.getName(), config.getAuthenticated());
        client = clientFactory.apply(config);
      }
      return client;
    }
  }

  /**
   * Builds a RESTEasy {@link Client}, applying the config truststore and Bearer authentication when
   * configured.
   */
  public static Client buildHttpClient(ClientConfig config, TokenProvider tokenProvider) {
    if (config.isAuthenticated()) {
      requireHttpsEndpoint(config.getName(), config.getUri());
      if (tokenProvider == null) {
        throw new IllegalStateException(
            "Client '%s' is authenticated but no token provider is configured"
                .formatted(config.getName()));
      }
    }

    var httpClientBuilder = ResteasyClientBuilder.newBuilder();
    Duration readTimeout = config.getReadTimeout();
    if (readTimeout != null && !readTimeout.isZero() && !readTimeout.isNegative()) {
      httpClientBuilder =
          httpClientBuilder.readTimeout(readTimeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    if (httpClientBuilder instanceof ResteasyClientBuilder resteasyClientBuilder) {
      Integer maxConnections = config.getMaxConnections();
      if (maxConnections != null && maxConnections > 0) {
        httpClientBuilder = resteasyClientBuilder.connectionPoolSize(maxConnections);
      }

      Duration connectionTtl = config.getConnectionTtl();
      if (connectionTtl != null && !connectionTtl.isZero() && !connectionTtl.isNegative()) {
        httpClientBuilder =
            resteasyClientBuilder.connectionTTL(connectionTtl.toMillis(), TimeUnit.MILLISECONDS);
      }
    }

    SSLContext sslContext = createSslContext(config);
    if (sslContext != null) {
      httpClientBuilder = httpClientBuilder.sslContext(sslContext);
    }

    Client client = httpClientBuilder.build();
    if (config.isAuthenticated()) {
      client.register(new BearerAuthFilter(tokenProvider));
    }

    return client;
  }

  /** Builds a JDK HTTP client using the configured truststore. */
  public static HttpClient buildHttpClient(ClientConfig config) {
    if (config.isAuthenticated()) {
      requireHttpsEndpoint(config.getName(), config.getUri());
    }
    HttpClient.Builder clientBuilder = HttpClient.newBuilder();
    SSLContext sslContext = createSslContext(config);
    if (sslContext != null) {
      clientBuilder.sslContext(sslContext);
    }
    return clientBuilder.build();
  }

  private static SSLContext createSslContext(ClientConfig config) {
    TrustManager[] trustManagers = buildTrustManagers(config);
    if (trustManagers == null) {
      return null;
    }

    try {
      SSLContext sslContext = SSLContext.getInstance("TLS");
      sslContext.init(null, trustManagers, null);
      return sslContext;
    } catch (Exception e) {
      throw new IllegalStateException("Failed to build HTTP client SSL context", e);
    }
  }

  /** Operation against the configured client. */
  @FunctionalInterface
  public interface Call<C> {
    void run(C client) throws Exception;
  }
}
