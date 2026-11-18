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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.redhat.swatch.kessel.KesselAuthorizationClient;
import com.redhat.swatch.kessel.KesselClientConfig;
import com.redhat.swatch.kessel.KesselMetricsRecorder;
import com.redhat.swatch.kessel.SwatchKesselApi;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.project_kessel.api.inventory.v1beta2.Allowed;
import org.project_kessel.api.inventory.v1beta2.CheckRequest;
import org.project_kessel.api.inventory.v1beta2.CheckResponse;
import org.project_kessel.api.inventory.v1beta2.KesselInventoryServiceGrpc.KesselInventoryServiceBlockingStub;

@ExtendWith(MockitoExtension.class)
class KesselAuthorizationServiceTest {

  KesselAuthorizationService service;
  RhIdentityPrincipalFactory identityFactory;
  ConcurrentHashMap<String, String> workspaceIds;

  @Mock KesselInventoryServiceBlockingStub stub;

  @BeforeEach
  void setup() {
    lenient().when(stub.withDeadlineAfter(anyLong(), any(TimeUnit.class))).thenReturn(stub);

    workspaceIds = new ConcurrentHashMap<>();
    workspaceIds.put("org123", "test-workspace-id");
    var client = testClient();
    client.setStub(stub);
    service = new KesselAuthorizationService(client);

    identityFactory = new RhIdentityPrincipalFactory();
    identityFactory.mapper = new ObjectMapper();
  }

  private SwatchKesselApi testClient() {
    return new SwatchKesselApi(
        KesselClientConfig.builder()
            .name("kessel")
            .uri("localhost:9000")
            .authenticated(false)
            .readTimeout(Duration.ofSeconds(5))
            .insecure(true)
            .timeoutMs(5000)
            .build(),
        workspaceIds::get,
        KesselMetricsRecorder.NOOP,
        null);
  }

  private RhIdentityPrincipal principalFromJson(String json) {
    try {
      return identityFactory.fromJson(json);
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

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
  void checkAccessReturnsTrueWhenAllowed() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    assertTrue(service.checkAccess(principal, "subscriptions:*:*"));
  }

  @Test
  void checkAccessReturnsFalseWhenDenied() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_FALSE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    assertFalse(service.checkAccess(principal, "subscriptions:*:*"));
  }

  @Test
  void checkAccessReturnsFalseOnTransientGrpcError() {
    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.UNAVAILABLE));

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    assertFalse(service.checkAccess(principal, "subscriptions:*:*"));
  }

  @Test
  void checkAccessReturnsFalseOnNonTransientGrpcError() {
    when(stub.check(any(CheckRequest.class)))
        .thenThrow(new StatusRuntimeException(Status.PERMISSION_DENIED));

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    assertFalse(service.checkAccess(principal, "subscriptions:*:*"));
  }

  @Test
  void checkAccessBuildsCorrectRequestForUserPrincipal() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    service.checkAccess(principal, "subscriptions:reports:read");

    var captor = ArgumentCaptor.forClass(CheckRequest.class);
    verify(stub).check(captor.capture());

    var request = captor.getValue();
    assertEquals("subscriptions_report_view", request.getRelation());
    assertEquals("principal", request.getSubject().getResource().getResourceType());
    assertEquals("redhat/user123", request.getSubject().getResource().getResourceId());
    assertEquals("workspace", request.getObject().getResourceType());
    assertEquals("test-workspace-id", request.getObject().getResourceId());
  }

  @Test
  void getPermissionsReturnsSingleReaderPermissionWhenAllowed() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    List<String> permissions = service.getPermissions(principal);

    assertEquals(List.of("subscriptions:reports:read"), permissions);
    verify(stub, times(1)).check(any(CheckRequest.class));
  }

  @Test
  void getPermissionsReturnsEmptyWhenNoneGranted() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_FALSE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    List<String> permissions = service.getPermissions(principal);

    assertTrue(permissions.isEmpty());
  }

  @Test
  void checkAccessReturnsFalseWhenPrincipalIdMissing() {
    var principal =
        principalFromJson(
            """
            {
              "identity": {
                "type": "User",
                "org_id": "org123"
              }
            }
            """);
    assertFalse(service.checkAccess(principal, "subscriptions:*:*"));
  }

  @Test
  void checkAccessUsesCachedWorkspaceIdAcrossMultipleCalls() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    service.checkAccess(principal, "subscriptions:*:*");
    service.checkAccess(principal, "subscriptions:reports:read");

    var captor = ArgumentCaptor.forClass(CheckRequest.class);
    verify(stub, times(2)).check(captor.capture());

    for (var request : captor.getAllValues()) {
      assertEquals("test-workspace-id", request.getObject().getResourceId());
    }
  }

  @Test
  void checkAccessUsesDifferentWorkspacePerOrg() {
    workspaceIds.put("org456", "other-workspace-id");

    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    var principal1 = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    service.checkAccess(principal1, "subscriptions:*:*");

    var principal2 =
        principalFromJson(
            """
            {
              "identity": {
                "type": "User",
                "org_id": "org456",
                "user": {
                  "user_id": "user456"
                }
              }
            }
            """);
    service.checkAccess(principal2, "subscriptions:*:*");

    var captor = ArgumentCaptor.forClass(CheckRequest.class);
    verify(stub, times(2)).check(captor.capture());

    assertEquals("test-workspace-id", captor.getAllValues().get(0).getObject().getResourceId());
    assertEquals("other-workspace-id", captor.getAllValues().get(1).getObject().getResourceId());
  }

  @Test
  void getPermissionsMakesSingleCheckCallDueToDedup() {
    when(stub.check(any(CheckRequest.class)))
        .thenReturn(CheckResponse.newBuilder().setAllowed(Allowed.ALLOWED_TRUE).build());

    var principal = principalFromJson(RhIdentityUtils.CUSTOMER_IDENTITY_JSON);
    List<String> permissions = service.getPermissions(principal);

    assertEquals(List.of("subscriptions:reports:read"), permissions);
    verify(stub, times(1)).check(any(CheckRequest.class));
  }
}
