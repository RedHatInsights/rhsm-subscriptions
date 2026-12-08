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
package com.redhat.swatch.contract.test.resources;

import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.redhat.swatch.contract.PathUtils;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.nio.file.Path;
import java.util.Map;

/**
 * WireMock + export-service config for auth wiring tests. Init arg {@code authenticated} selects
 * Bearer ({@code true}) vs PSK ({@code false}).
 */
public class ExportApiAuthWireMockResource implements QuarkusTestResourceLifecycleManager {

  private static final String STORE_PASSWORD = "password";
  private static final Path TLS_RESOURCES =
      Path.of(PathUtils.PROJECT_DIRECTORY, "../clients-core/src/test/resources")
          .toAbsolutePath()
          .normalize();

  private WireMockServer wireMockServer;
  private String authenticated = "true";

  @Override
  public void init(Map<String, String> initArgs) {
    if (initArgs != null && initArgs.containsKey("authenticated")) {
      authenticated = initArgs.get("authenticated");
    }
  }

  @Override
  public Map<String, String> start() {
    wireMockServer =
        new WireMockServer(
            wireMockConfig()
                .httpDisabled(true)
                .dynamicHttpsPort()
                .keystorePath(TLS_RESOURCES.resolve("server.jks").toString())
                .keystorePassword(STORE_PASSWORD)
                .stubRequestLoggingDisabled(true)
                .maxLoggedResponseSize(1000));
    wireMockServer.start();
    wireMockServer.stubFor(post(urlPathMatching("/internal/export/.*")).willReturn(ok()));
    String endpoint = "https://localhost:" + wireMockServer.httpsPort();
    return Map.of(
        "EXPORT_SERVICE_ENDPOINT",
        endpoint,
        "EXPORT_SERVICE_AUTHENTICATED",
        authenticated,
        "EXPORT_SERVICE_TRUST_STORE_PATH",
        TLS_RESOURCES.resolve("test-ca.jks").toString(),
        "EXPORT_SERVICE_TRUST_STORE_PASSWORD",
        STORE_PASSWORD,
        "EXPORT_SERVICE_TRUST_STORE_TYPE",
        "JKS",
        "SWATCH_EXPORT_PSK",
        "placeholder");
  }

  @Override
  public void stop() {
    if (wireMockServer != null) {
      wireMockServer.stop();
      wireMockServer = null;
    }
  }

  @Override
  public void inject(TestInjector testInjector) {
    testInjector.injectIntoFields(
        wireMockServer,
        new TestInjector.AnnotatedAndMatchesType(InjectWireMock.class, WireMockServer.class));
  }
}
