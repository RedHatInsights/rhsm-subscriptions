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
package com.redhat.swatch.kessel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.util.Pair;
import io.grpc.ConnectivityState;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.io.File;
import java.lang.reflect.Field;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;
import org.project_kessel.api.auth.OAuth2ClientCredentials;
import org.project_kessel.api.auth.RefreshTokenResponse;
import org.project_kessel.api.inventory.v1beta2.Allowed;
import org.project_kessel.api.inventory.v1beta2.CheckRequest;
import org.project_kessel.api.inventory.v1beta2.CheckResponse;
import org.project_kessel.api.inventory.v1beta2.ClientBuilder;
import org.project_kessel.api.inventory.v1beta2.KesselInventoryServiceGrpc;
import org.project_kessel.api.inventory.v1beta2.KesselInventoryServiceGrpc.KesselInventoryServiceBlockingStub;

@ExtendWith(MockitoExtension.class)
class KesselAuthorizationClientTest {

  private static final String ORG_ID = "org123";
  private static final String ENDPOINT = "localhost:9000";
  private static final long TIMEOUT_MS = 5000;
  private static final Metadata.Key<String> AUTHORIZATION_HEADER =
      Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

  KesselAuthorizationClient client;

  @Mock KesselInventoryServiceBlockingStub stub;
  @Mock ManagedChannel channel;

  @BeforeEach
  void setup() throws Exception {
    lenient().when(stub.withDeadlineAfter(anyLong(), any(TimeUnit.class))).thenReturn(stub);
    lenient().when(channel.getState(false)).thenReturn(ConnectivityState.READY);

    client = newClient(orgId -> "default");
    client.setStub(stub);
    setChannel(client, channel);
  }

  // --- Permission mapping tests ---

  @Test
  void permissionMappingUsesKesselV2RelationNames() {
    assertEquals(
        "subscriptions_report_view",
        KesselAuthorizationClient.mapPermissionToRelation("subscriptions:*:*"));
    assertEquals(
        "subscriptions_report_view",
        KesselAuthorizationClient.mapPermissionToRelation("subscriptions:reports:read"));
  }

  @Test
  void mapPermissionToRelationThrowsForUnknown() {
    assertThrows(
        IllegalArgumentException.class,
        () -> KesselAuthorizationClient.mapPermissionToRelation("unknown:permission:value"));
  }

  // --- checkAccess tests ---

  @Test
  void checkAccessReturnsTrueWhenAllowed() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    assertTrue(client.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  @Test
  void checkAccessReturnsFalseWhenDenied() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_FALSE).build());

    assertFalse(client.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  @Test
  void checkAccessReturnsFalseOnNonTransientGrpcError() {
    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.PERMISSION_DENIED));

    assertFalse(client.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  @Test
  void checkAccessReturnsFalseWhenStubIsNull() {
    var uninitializedClient = newClient(orgId -> "default");
    assertFalse(uninitializedClient.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  @Test
  void authenticatedClientUsesTlsOAuthConfiguration() {
    var oauth2Credentials = mock(OAuth2ClientCredentials.class);
    try (MockedConstruction<ClientBuilder> builders =
        mockConstruction(
            ClientBuilder.class,
            (builder, context) -> {
              when(builder.oauth2ClientAuthenticated(oauth2Credentials, null)).thenReturn(builder);
              when(builder.build()).thenReturn(Pair.of(stub, channel));
            })) {
      var authenticatedClient =
          new KesselAuthorizationClient(
              kesselConfig(true),
              orgId -> "default",
              KesselMetricsRecorder.NOOP,
              oauth2Credentials);

      authenticatedClient.init();

      assertNotNull(authenticatedClient.getClient());
      var builder = builders.constructed().getFirst();
      verify(builder).oauth2ClientAuthenticated(oauth2Credentials, null);
      verify(builder).build();
      authenticatedClient.shutdown();
    }
  }

  @Test
  void authenticatedClientTrustsConfiguredCaAndSendsBearerToken() throws Exception {
    var authorizationHeader = new AtomicReference<String>();
    ServerInterceptor captureAuthorization =
        new ServerInterceptor() {
          @Override
          public <RequestT, ResponseT> ServerCall.Listener<RequestT> interceptCall(
              ServerCall<RequestT, ResponseT> call,
              Metadata headers,
              ServerCallHandler<RequestT, ResponseT> next) {
            authorizationHeader.set(headers.get(AUTHORIZATION_HEADER));
            return next.startCall(call, headers);
          }
        };
    Server server =
        ServerBuilder.forPort(0)
            .useTransportSecurity(tlsResource("server.crt"), tlsResource("server.key"))
            .addService(ServerInterceptors.intercept(new TestKesselService(), captureAuthorization))
            .build()
            .start();
    var oauth2Credentials = mock(OAuth2ClientCredentials.class);
    when(oauth2Credentials.getToken())
        .thenReturn(new RefreshTokenResponse("test-token", LocalDateTime.now().plusHours(1)));
    var config =
        KesselClientConfig.builder()
            .name("kessel")
            .uri("localhost:" + server.getPort())
            .authenticated(true)
            .readTimeout(Duration.ofMillis(TIMEOUT_MS))
            .trustStorePath(tlsResource("test-ca.jks").getPath())
            .trustStorePassword("password".toCharArray())
            .trustStoreType("JKS")
            .timeoutMs(TIMEOUT_MS)
            .build();
    var authenticatedClient =
        new KesselAuthorizationClient(
            config, orgId -> "default", KesselMetricsRecorder.NOOP, oauth2Credentials);

    try {
      authenticatedClient.init();

      assertTrue(authenticatedClient.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
      assertEquals("Bearer test-token", authorizationHeader.get());
    } finally {
      authenticatedClient.shutdown();
      server.shutdownNow();
      server.awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void authenticatedClientUsesOAuth2TlsTransport() {
    var oauth2Credentials = mock(OAuth2ClientCredentials.class);
    try (MockedConstruction<ClientBuilder> builders =
        mockConstruction(
            ClientBuilder.class,
            (builder, context) -> {
              when(builder.oauth2ClientAuthenticated(oauth2Credentials, null)).thenReturn(builder);
              when(builder.build()).thenReturn(Pair.of(stub, channel));
            })) {
      var authenticatedClient =
          new KesselAuthorizationClient(
              kesselConfig(true),
              orgId -> "default",
              KesselMetricsRecorder.NOOP,
              oauth2Credentials);

      authenticatedClient.init();

      var builder = builders.constructed().getFirst();
      verify(builder).oauth2ClientAuthenticated(oauth2Credentials, null);
      verify(builder, never()).insecure();
      verify(builder).build();
      authenticatedClient.shutdown();
    }
  }

  @Test
  void unauthenticatedClientUsesPlaintextTransport() {
    try (MockedConstruction<ClientBuilder> builders =
        mockConstruction(
            ClientBuilder.class,
            (builder, context) -> {
              when(builder.insecure()).thenReturn(builder);
              when(builder.build()).thenReturn(Pair.of(stub, channel));
            })) {
      var unauthenticatedClient =
          new KesselAuthorizationClient(
              kesselConfig(false), orgId -> "default", KesselMetricsRecorder.NOOP, null);

      unauthenticatedClient.init();

      var builder = builders.constructed().getFirst();
      verify(builder).insecure();
      verify(builder, never()).oauth2ClientAuthenticated(any());
      verify(builder).build();
      unauthenticatedClient.shutdown();
    }
  }

  @Test
  void authenticatedClientWithoutCredentialsFailsClosed() {
    var config = kesselConfig(true);
    var authenticatedClient =
        new KesselAuthorizationClient(config, orgId -> "default", KesselMetricsRecorder.NOOP, null);

    authenticatedClient.init();

    assertFalse(authenticatedClient.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
    authenticatedClient.shutdown();
  }

  @Test
  void checkAccessBuildsCorrectRequest() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    client.checkAccess("user123", "subscriptions:reports:read", ORG_ID);

    var captor = ArgumentCaptor.forClass(CheckRequest.class);
    verify(stub).check(captor.capture());

    var request = captor.getValue();
    assertEquals("subscriptions_report_view", request.getRelation());
    assertEquals("principal", request.getSubject().getResource().getResourceType());
    assertEquals("redhat/user123", request.getSubject().getResource().getResourceId());
    assertEquals("rbac", request.getSubject().getResource().getReporter().getType());
    assertEquals("workspace", request.getObject().getResourceType());
    assertEquals("default", request.getObject().getResourceId());
  }

  @Test
  void checkAccessUsesWorkspaceFromResolver() {
    var customClient = newClient(orgId -> "workspace-" + orgId);
    customClient.setStub(stub);
    try {
      setChannel(customClient, channel);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }

    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    customClient.checkAccess("user123", "subscriptions:reports:read", "myorg");

    var captor = ArgumentCaptor.forClass(CheckRequest.class);
    verify(stub).check(captor.capture());
    assertEquals("workspace-myorg", captor.getValue().getObject().getResourceId());
  }

  // --- getPermissions tests (with dedup) ---

  @Test
  void getPermissionsReturnsSingleReaderPermissionWhenAllowed() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    List<String> permissions = client.getPermissions("user123", ORG_ID);

    assertEquals(List.of("subscriptions:reports:read"), permissions);
    verify(stub, times(1)).check(any(CheckRequest.class));
  }

  @Test
  void getPermissionsReturnsEmptyWhenDenied() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_FALSE).build());

    List<String> permissions = client.getPermissions("user123", ORG_ID);

    assertTrue(permissions.isEmpty());
    verify(stub, times(1)).check(any(CheckRequest.class));
  }

  @Test
  void getPermissionsReturnsEmptyForNullSubjectId() {
    assertTrue(client.getPermissions(null, ORG_ID).isEmpty());
  }

  @Test
  void getPermissionsReturnsEmptyForBlankSubjectId() {
    assertTrue(client.getPermissions("  ", ORG_ID).isEmpty());
  }

  // --- Resilience: retry on transient failure then succeed ---

  @Test
  void checkAccessRetriesOnTransientFailureThenSucceeds() {
    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.UNAVAILABLE))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    assertTrue(client.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
    verify(stub, times(2)).check(any(CheckRequest.class));
  }

  // --- Resilience: exhaust retries, fail closed ---

  @Test
  void checkAccessFailsClosedAfterExhaustingRetries() {
    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.UNAVAILABLE));

    assertFalse(client.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
    verify(stub, times(KesselAuthorizationClient.MAX_RETRIES + 1)).check(any(CheckRequest.class));
  }

  // --- Resilience: UNAUTHENTICATED triggers channel recreation ---

  @Test
  void checkAccessRecreatesChannelOnUnauthenticated() {
    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.UNAUTHENTICATED));

    client.checkAccess("user123", "subscriptions:reports:read", ORG_ID);

    verify(channel).shutdown();
  }

  // --- Resilience: channel SHUTDOWN triggers recreation ---

  @Test
  void getClientRecreatesChannelWhenShutdown() {
    when(channel.getState(false)).thenReturn(ConnectivityState.SHUTDOWN);

    client.getClient();

    verify(channel).shutdown();
  }

  // --- Resilience: synchronized recreation prevents duplicate channels ---

  @Test
  void initializeChannelSkipsIfAlreadyRecreatedByAnotherThread() throws Exception {
    ManagedChannel newChannel = mock(ManagedChannel.class, "newChannel");

    setChannel(client, newChannel);

    client.initializeChannel("test", channel);

    Field channelField = KesselAuthorizationClient.class.getDeclaredField("channel");
    channelField.setAccessible(true);
    var currentChannel = channelField.get(client);
    assertEquals(
        newChannel,
        currentChannel,
        "Channel should not have been replaced since brokenChannel != current channel");
  }

  // --- Metrics tests ---

  @Test
  void permissionDeniedRecordsCallerNotAuthorizedExactlyOnce() throws Exception {
    var mockRecorder = mock(KesselMetricsRecorder.class);
    var clientWithMetrics = newClient(orgId -> "default", mockRecorder);
    clientWithMetrics.setStub(stub);
    setChannel(clientWithMetrics, channel);

    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.PERMISSION_DENIED));

    clientWithMetrics.checkAccess("user123", "subscriptions:reports:read", ORG_ID);

    // Verify recordCallerNotAuthorized called exactly ONCE (not twice)
    verify(mockRecorder, times(1)).recordCallerNotAuthorized();
  }

  @Test
  void userPermissionGrantedRecordsMetric() throws Exception {
    var mockRecorder = mock(KesselMetricsRecorder.class);
    var clientWithMetrics = newClient(orgId -> "default", mockRecorder);
    clientWithMetrics.setStub(stub);
    setChannel(clientWithMetrics, channel);

    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    assertTrue(clientWithMetrics.checkAccess("user123", "subscriptions:reports:read", ORG_ID));

    verify(mockRecorder, times(1)).recordUserPermissionGranted();
    verify(mockRecorder, times(0)).recordUserPermissionDenied();
  }

  @Test
  void userPermissionDeniedRecordsMetric() throws Exception {
    var mockRecorder = mock(KesselMetricsRecorder.class);
    var clientWithMetrics = newClient(orgId -> "default", mockRecorder);
    clientWithMetrics.setStub(stub);
    setChannel(clientWithMetrics, channel);

    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_FALSE).build());

    assertFalse(clientWithMetrics.checkAccess("user123", "subscriptions:reports:read", ORG_ID));

    verify(mockRecorder, times(0)).recordUserPermissionGranted();
    verify(mockRecorder, times(1)).recordUserPermissionDenied();
  }

  @Test
  void metricsExceptionDoesNotBreakPermissionGranted() throws Exception {
    var mockRecorder = mock(KesselMetricsRecorder.class);
    doThrow(new RuntimeException("Metrics recorder failed"))
        .when(mockRecorder)
        .recordUserPermissionGranted();

    var clientWithMetrics = newClient(orgId -> "default", mockRecorder);
    clientWithMetrics.setStub(stub);
    setChannel(clientWithMetrics, channel);

    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    // Should still return true even though metrics recording failed
    assertTrue(clientWithMetrics.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  @Test
  void metricsExceptionDoesNotBreakPermissionDenied() throws Exception {
    var mockRecorder = mock(KesselMetricsRecorder.class);
    doThrow(new RuntimeException("Metrics recorder failed"))
        .when(mockRecorder)
        .recordUserPermissionDenied();

    var clientWithMetrics = newClient(orgId -> "default", mockRecorder);
    clientWithMetrics.setStub(stub);
    setChannel(clientWithMetrics, channel);

    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_FALSE).build());

    // Should still return false even though metrics recording failed
    assertFalse(clientWithMetrics.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  @Test
  void metricsExceptionDoesNotBreakCallerNotAuthorized() throws Exception {
    var mockRecorder = mock(KesselMetricsRecorder.class);
    doThrow(new RuntimeException("Metrics recorder failed"))
        .when(mockRecorder)
        .recordCallerNotAuthorized();

    var clientWithMetrics = newClient(orgId -> "default", mockRecorder);
    clientWithMetrics.setStub(stub);
    setChannel(clientWithMetrics, channel);

    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.PERMISSION_DENIED));

    // Should still return false even though metrics recording failed
    assertFalse(clientWithMetrics.checkAccess("user123", "subscriptions:reports:read", ORG_ID));
  }

  private static KesselAuthorizationClient newClient(WorkspaceResolver workspaceResolver) {
    return new KesselAuthorizationClient(kesselConfig(), workspaceResolver);
  }

  private static KesselAuthorizationClient newClient(
      WorkspaceResolver workspaceResolver, KesselMetricsRecorder metricsRecorder) {
    return new KesselAuthorizationClient(kesselConfig(), workspaceResolver, metricsRecorder);
  }

  private static KesselClientConfig kesselConfig() {
    return kesselConfig(false);
  }

  private static KesselClientConfig kesselConfig(boolean authenticated) {
    return KesselClientConfig.builder()
        .name("kessel")
        .uri(ENDPOINT)
        .authenticated(authenticated)
        .readTimeout(Duration.ofMillis(TIMEOUT_MS))
        .timeoutMs(TIMEOUT_MS)
        .build();
  }

  private static final class TestKesselService
      extends KesselInventoryServiceGrpc.KesselInventoryServiceImplBase {

    @Override
    public void check(CheckRequest request, StreamObserver<CheckResponse> responseObserver) {
      responseObserver.onNext(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());
      responseObserver.onCompleted();
    }
  }

  private static File tlsResource(String fileName) throws Exception {
    URL resource = KesselAuthorizationClientTest.class.getResource("/tls/" + fileName);
    if (resource == null) {
      throw new IllegalStateException("Missing TLS test resource: " + fileName);
    }
    try {
      return Path.of(resource.toURI()).toFile();
    } catch (URISyntaxException e) {
      throw new IllegalStateException("Invalid TLS test resource URI: " + fileName, e);
    }
  }

  private static void setChannel(KesselAuthorizationClient targetClient, ManagedChannel ch)
      throws Exception {
    Field channelField = KesselAuthorizationClient.class.getDeclaredField("channel");
    channelField.setAccessible(true);
    channelField.set(targetClient, ch);
  }
}
