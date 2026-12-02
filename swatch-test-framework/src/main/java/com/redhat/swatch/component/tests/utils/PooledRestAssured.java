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
package com.redhat.swatch.component.tests.utils;

import io.restassured.RestAssured;
import io.restassured.config.HttpClientConfig;
import io.restassured.config.HttpClientType;
import io.restassured.config.RestAssuredConfig;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.hc.client5.http.classic.ExecChain;
import org.apache.hc.client5.http.classic.ExecChainHandler;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

/**
 * Shared Apache HttpClient for RestAssured so HTTP keep-alive reuses localhost sockets. Fabric8
 * LocalPortForward opens a Kubernetes websocket per TCP connect; a new client per request leaks
 * native threads.
 *
 * <p>RestAssured 7 uses Apache HttpClient 5 through its supported HTTP-client module. The
 * connection manager is supplied through RestAssured's client customizer so the pool remains shared
 * by requests while retaining the framework's limits and stale-connection handling.
 *
 * <p>Fabric8 port-forwards close idle TCP without Apache noticing. Unbounded keep-alive then reuses
 * a dead socket ({@code NoHttpResponseException}). Keep-alive is capped and idle connections are
 * closed on that same interval.
 */
public final class PooledRestAssured {

  private static final int MAX_TOTAL = 64;
  private static final int MAX_PER_ROUTE = 8;
  private static final int KEEP_ALIVE_MAX_TOTAL = 8;
  private static final int KEEP_ALIVE_MAX_PER_ROUTE = 2;
  private static final int SO_TIMEOUT_MS = 30_000;
  private static final int CONNECT_TIMEOUT_MS = 10_000;
  static final int KEEP_ALIVE_MS = 3_000;
  private static final long IDLE_TIMEOUT_SECONDS = 3L;
  private static final int MAX_RETRIES = 3;
  public static final String RETRYABLE_REQUEST_HEADER = "X-Swatch-Retry-On-Connection-Failure";
  private static final Set<String> RETRIABLE_METHODS =
      Set.of("GET", "HEAD", "OPTIONS", "DELETE", "POST", "PUT");
  private static final List<PoolingHttpClientConnectionManager> MANAGERS =
      new CopyOnWriteArrayList<>();
  private static final ScheduledExecutorService EVICTOR =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "pooled-restassured-evictor");
        thread.setDaemon(true);
        return thread;
      });
  private static final RestAssuredConfig CONFIG = buildConfig(MAX_TOTAL, MAX_PER_ROUTE);
  private static final RestAssuredConfig KEEP_ALIVE_CONFIG =
      buildConfig(KEEP_ALIVE_MAX_TOTAL, KEEP_ALIVE_MAX_PER_ROUTE);

  static {
    startEvictor();
    install();
  }

  private PooledRestAssured() {}

  public static void install() {
    RestAssured.config = CONFIG;
  }

  public static RestAssuredConfig config() {
    return CONFIG;
  }

  public static RestAssuredConfig keepAliveConfig() {
    return KEEP_ALIVE_CONFIG;
  }

  static int leasedCount() {
    int leased = 0;
    for (PoolingHttpClientConnectionManager manager : MANAGERS) {
      leased += manager.getTotalStats().getLeased();
    }
    return leased;
  }

  private static RestAssuredConfig buildConfig(int maxTotal, int maxPerRoute) {
    PoolingHttpClientConnectionManager connections =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setMaxConnTotal(maxTotal)
            .setMaxConnPerRoute(maxPerRoute)
            .setDefaultConnectionConfig(
                ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.ofMilliseconds(CONNECT_TIMEOUT_MS))
                    .setSocketTimeout(Timeout.ofMilliseconds(SO_TIMEOUT_MS))
                    .setValidateAfterInactivity(TimeValue.ofMilliseconds(KEEP_ALIVE_MS))
                    .build())
            .build();
    MANAGERS.add(connections);

    return RestAssuredConfig.config()
        .httpClient(
            HttpClientConfig.httpClientConfig()
                .client(HttpClientType.APACHE5)
                .customizeClient(
                    HttpClientBuilder.class,
                    builder ->
                        builder
                            .setConnectionManager(connections)
                            .setKeepAliveStrategy(
                                (response, context) -> TimeValue.ofMilliseconds(KEEP_ALIVE_MS))
                            .addExecInterceptorFirst(
                                "swatch-retry-on-no-response", new RetryOnNoResponse()))
                .reuseHttpClientInstance());
  }

  /**
   * Retries safe requests when a port-forward drops a pooled socket before the response arrives.
   */
  private static final class RetryOnNoResponse implements ExecChainHandler {

    @Override
    public ClassicHttpResponse execute(
        ClassicHttpRequest request, ExecChain.Scope scope, ExecChain chain)
        throws IOException, HttpException {
      ClassicHttpRequest currentRequest = request;
      for (int executionCount = 1; ; executionCount++) {
        try {
          return chain.proceed(currentRequest, scope);
        } catch (IOException exception) {
          if (executionCount >= MAX_RETRIES || !isRetriable(currentRequest)) {
            throw exception;
          }
          currentRequest = ClassicRequestBuilder.copy(scope.originalRequest).build();
        }
      }
    }

    private static boolean isRetriable(ClassicHttpRequest request) {
      if (!RETRIABLE_METHODS.contains(request.getMethod())) {
        return false;
      }
      var entity = request.getEntity();
      return entity == null
          || (entity.isRepeatable()
              && ("PUT".equals(request.getMethod())
                  || entity.getContentLength() == 0
                  || request.containsHeader(RETRYABLE_REQUEST_HEADER)));
    }
  }

  private static void startEvictor() {
    EVICTOR.scheduleAtFixedRate(
        PooledRestAssured::evictIdleConnections,
        IDLE_TIMEOUT_SECONDS,
        IDLE_TIMEOUT_SECONDS,
        TimeUnit.SECONDS);
    // JVM exit is suite teardown for Surefire. RestService.stop() must not shut down these
    // managers: other services still use the shared pool.
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(PooledRestAssured::shutdownManagers, "pooled-restassured-shutdown"));
  }

  private static void evictIdleConnections() {
    for (PoolingHttpClientConnectionManager manager : MANAGERS) {
      manager.closeExpired();
      manager.closeIdle(TimeValue.ofSeconds(IDLE_TIMEOUT_SECONDS));
    }
  }

  private static void shutdownManagers() {
    EVICTOR.shutdownNow();
    for (PoolingHttpClientConnectionManager manager : MANAGERS) {
      manager.close();
    }
  }
}
