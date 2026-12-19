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
package com.redhat.swatch.clients.utils;

import com.redhat.swatch.clients.ClientConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public final class ClientUtils {
  private ClientUtils() {}

  /**
   * Builds trust managers from the configured truststore.
   *
   * @return trust managers, or null when no truststore is configured
   */
  public static TrustManager[] buildTrustManagers(ClientConfig config) {
    KeyStore trustStore = loadTrustStore(config);
    if (trustStore == null) {
      return null;
    }

    try {
      return loadTrustManagers(trustStore);
    } catch (Exception e) {
      throw new IllegalStateException("Failed to build client trust managers", e);
    }
  }

  /**
   * Ensures an endpoint carrying authenticated requests uses HTTPS.
   *
   * @param clientName client name used in the error message
   * @param endpoint endpoint to validate
   */
  public static void requireHttpsEndpoint(String clientName, String endpoint) {
    if (endpoint == null || endpoint.isBlank()) {
      throw httpsEndpointRequiredException(clientName);
    }

    URI uri;
    try {
      uri = URI.create(endpoint);
    } catch (IllegalArgumentException e) {
      throw httpsEndpointRequiredException(clientName);
    }
    if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
      throw httpsEndpointRequiredException(clientName);
    }
  }

  private static IllegalStateException httpsEndpointRequiredException(String clientName) {
    return new IllegalStateException(
        "Authenticated client '%s' requires an HTTPS endpoint".formatted(clientName));
  }

  private static KeyStore loadTrustStore(ClientConfig config) {
    String path = config.getTrustStorePath();
    if (path == null || path.isBlank()) {
      return null;
    }

    char[] password = config.getTrustStorePassword();
    String type = config.getTrustStoreType();
    String resolvedType = type == null || type.isBlank() ? KeyStore.getDefaultType() : type;
    try {
      KeyStore keyStore = KeyStore.getInstance(resolvedType);
      try (InputStream input = openInputStream(path)) {
        keyStore.load(input, password == null || password.length == 0 ? null : password);
      }
      return keyStore;
    } catch (Exception e) {
      throw new IllegalStateException("Failed to load truststore from " + path, e);
    }
  }

  private static TrustManager[] loadTrustManagers(KeyStore trustStore) throws Exception {
    if (trustStore == null) {
      return null;
    }
    TrustManagerFactory trustManagerFactory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trustManagerFactory.init(trustStore);
    return trustManagerFactory.getTrustManagers();
  }

  private static InputStream openInputStream(String path) throws IOException {
    if (path.startsWith("file:")) {
      return Files.newInputStream(Path.of(URI.create(path)));
    }
    try {
      URI uri = URI.create(path);
      if (uri.isAbsolute()) {
        return uri.toURL().openStream();
      }
    } catch (IllegalArgumentException | MalformedURLException e) {
      // Fall through to a regular filesystem path.
      log.debug("Failed to open URL {}. Trying regular filesystem path.", path, e);
    }

    return Files.newInputStream(Path.of(path));
  }
}
