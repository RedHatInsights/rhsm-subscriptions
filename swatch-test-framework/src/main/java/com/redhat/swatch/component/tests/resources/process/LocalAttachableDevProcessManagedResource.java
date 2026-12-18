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
package com.redhat.swatch.component.tests.resources.process;

import static com.redhat.swatch.component.tests.utils.Ports.DEFAULT_HTTP_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.MANAGEMENT_PORT;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.SECURITY_HEADERS;

import com.redhat.swatch.component.tests.logging.Log;
import com.redhat.swatch.component.tests.logging.LoggingHandler;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

public abstract class LocalAttachableDevProcessManagedResource extends DevProcessManagedResource {

  private static final int HTTP_SCHEME_DEFAULT_PORT = 80;
  private static final int MAX_PROBE_RESPONSE_BYTES = 1024 * 1024;

  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
  private static final LoggingHandler EMPTY_LOGGING_HANDLER =
      new LoggingHandler() {
        @Override
        protected void handle() {}
      };

  private URI baseUri;
  private URI managementUri;
  private boolean attached;

  protected LocalAttachableDevProcessManagedResource(String service) {
    super(service);
  }

  protected final boolean configureTarget(
      String target, String baseUrl, String managementUrl, String propertyPrefix) {
    Target selectedTarget = Target.parse(target);
    if (selectedTarget == Target.MANAGED) {
      return false;
    }

    configureUrls(selectedTarget, baseUrl, managementUrl, propertyPrefix);
    try {
      validateAttachedService();
      attached = true;
      if (selectedTarget == Target.AUTO) {
        Log.info(context.getOwner(), "Attaching to existing local service at %s", baseUri);
      }
      return true;
    } catch (LocalServiceProbeException exception) {
      if (selectedTarget == Target.EXISTING) {
        throw exception;
      }
      Log.info(
          context.getOwner(),
          "No matching local service at %s (%s); starting a test-managed service",
          baseUri,
          exception.getMessage());
      return false;
    }
  }

  protected abstract void validateAttachedService();

  protected abstract int getManagedPort(int port);

  protected final HttpResponse<String> get(
      String path, boolean managementEndpoint, boolean acceptJson) {
    URI endpoint = endpoint(managementEndpoint ? managementUri : baseUri, path);
    HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5));
    SECURITY_HEADERS.forEach(request::header);
    if (acceptJson) {
      request.header("Accept", "application/json");
    }

    try {
      return HTTP_CLIENT.send(
          request.GET().build(), ignored -> new BoundedStringBodySubscriber(endpoint));
    } catch (IOException exception) {
      throw new LocalServiceProbeException(
          "Could not read response from existing service at " + endpoint, exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while checking existing service at " + endpoint, exception);
    }
  }

  protected final HttpResponse<String> requireSuccess(
      HttpResponse<String> response, String description) {
    if (response.statusCode() != 200) {
      throw new LocalServiceProbeException(description + " returned HTTP " + response.statusCode());
    }
    return response;
  }

  @Override
  public final int getMappedPort(int port) {
    if (!attached) {
      return getManagedPort(port);
    }

    URI uri = port == MANAGEMENT_PORT ? managementUri : baseUri;
    return uri.getPort();
  }

  @Override
  public final String getHost() {
    return attached ? baseUri.getHost() : super.getHost();
  }

  @Override
  protected final LoggingHandler getLoggingHandler() {
    return attached ? EMPTY_LOGGING_HANDLER : super.getLoggingHandler();
  }

  @Override
  public final void start() {
    if (attached) {
      validateAttachedService();
      return;
    }
    super.start();
  }

  @Override
  public final void stop() {
    if (!attached) {
      super.stop();
    }
  }

  @Override
  public final boolean isRunning() {
    if (!attached) {
      return super.isRunning();
    }
    try {
      validateAttachedService();
      return true;
    } catch (LocalServiceProbeException exception) {
      return false;
    }
  }

  private void configureUrls(
      Target target, String baseUrl, String managementUrl, String propertyPrefix) {
    if (baseUrl == null || baseUrl.isBlank()) {
      if (target == Target.EXISTING) {
        throw new IllegalArgumentException(
            propertyPrefix + ".base-url is required when target=existing");
      }
      baseUrl = "http://localhost:" + DEFAULT_HTTP_PORT;
    }

    baseUri = parseOrigin(baseUrl, propertyPrefix + ".base-url");
    managementUri =
        managementUrl == null || managementUrl.isBlank()
            ? withPort(baseUri, MANAGEMENT_PORT)
            : parseOrigin(managementUrl, propertyPrefix + ".management-url");
    if (!baseUri.getHost().equals(managementUri.getHost())) {
      throw new IllegalArgumentException("Application and management URLs must use the same host");
    }
  }

  private static URI endpoint(URI baseUri, String path) {
    if (path == null || !path.startsWith("/")) {
      throw new IllegalArgumentException("Service endpoint paths must start with '/'");
    }
    return URI.create(baseUri.toString().replaceAll("/+$", "") + path);
  }

  private static URI parseOrigin(String value, String property) {
    URI uri = URI.create(value);
    String path = uri.getPath();
    if (!"http".equalsIgnoreCase(uri.getScheme())
        || uri.getHost() == null
        || (path != null && !path.isEmpty() && !"/".equals(path))
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      throw new IllegalArgumentException(property + " must be an absolute HTTP origin URL");
    }
    return uri.getPort() >= 0 ? uri : withPort(uri, HTTP_SCHEME_DEFAULT_PORT);
  }

  private static URI withPort(URI uri, int port) {
    try {
      return new URI(uri.getScheme(), null, uri.getHost(), port, null, null, null);
    } catch (java.net.URISyntaxException exception) {
      throw new IllegalArgumentException("Could not create management URL from " + uri, exception);
    }
  }

  private static final class BoundedStringBodySubscriber
      implements HttpResponse.BodySubscriber<String> {

    private final URI endpoint;
    private final HttpResponse.BodySubscriber<String> delegate =
        HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
    private Flow.Subscription subscription;
    private boolean terminated;
    private long bytesReceived;

    private BoundedStringBodySubscriber(URI endpoint) {
      this.endpoint = endpoint;
    }

    @Override
    public CompletionStage<String> getBody() {
      return delegate.getBody();
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      this.subscription = subscription;
      delegate.onSubscribe(subscription);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
      if (terminated) {
        return;
      }

      long chunkSize = 0;
      for (ByteBuffer buffer : buffers) {
        chunkSize += buffer.remaining();
      }
      if (chunkSize > MAX_PROBE_RESPONSE_BYTES - bytesReceived) {
        terminated = true;
        subscription.cancel();
        delegate.onError(
            new IOException(
                "Response from "
                    + endpoint
                    + " exceeded the "
                    + MAX_PROBE_RESPONSE_BYTES
                    + " byte limit"));
        return;
      }

      bytesReceived += chunkSize;
      delegate.onNext(buffers);
    }

    @Override
    public void onError(Throwable throwable) {
      if (!terminated) {
        terminated = true;
        delegate.onError(throwable);
      }
    }

    @Override
    public void onComplete() {
      if (!terminated) {
        terminated = true;
        delegate.onComplete();
      }
    }
  }

  protected static final class LocalServiceProbeException extends RuntimeException {
    public LocalServiceProbeException(String message) {
      super(message);
    }

    public LocalServiceProbeException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  private enum Target {
    MANAGED,
    AUTO,
    EXISTING;

    private static Target parse(String value) {
      try {
        return valueOf(value.toUpperCase(Locale.ROOT));
      } catch (NullPointerException | IllegalArgumentException exception) {
        throw new IllegalArgumentException("Unsupported local service target: " + value, exception);
      }
    }
  }
}
