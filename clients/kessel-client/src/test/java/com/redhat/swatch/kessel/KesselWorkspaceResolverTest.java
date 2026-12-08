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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import com.redhat.swatch.clients.TokenProvider;
import com.redhat.swatch.clients.rbac.RbacClientConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.project_kessel.api.auth.AuthRequest;
import org.project_kessel.api.rbac.v2.FetchWorkspace;
import org.project_kessel.api.rbac.v2.Workspace;

class KesselWorkspaceResolverTest {

  private static final String RBAC_BASE_URL = "https://rbac.example";
  private static final TokenProvider TOKEN_PROVIDER = () -> "test-token";

  private MockedStatic<FetchWorkspace> fetchWorkspace;

  @BeforeEach
  void setUp() {
    fetchWorkspace = mockStatic(FetchWorkspace.class);
  }

  @AfterEach
  void tearDown() {
    fetchWorkspace.close();
  }

  @Test
  void cachesWorkspaceIdsByOrganization() {
    var workspace1 = workspace("workspace-org-1");
    var workspace2 = workspace("workspace-org-2");
    fetchWorkspace
        .when(() ->
            FetchWorkspace.fetchDefaultWorkspace(
                eq(RBAC_BASE_URL), eq("org-1"), isNull(AuthRequest.class), any(HttpClient.class)))
        .thenReturn(workspace1);
    fetchWorkspace
        .when(() ->
            FetchWorkspace.fetchDefaultWorkspace(
                eq(RBAC_BASE_URL), eq("org-2"), isNull(AuthRequest.class), any(HttpClient.class)))
        .thenReturn(workspace2);
    var resolver = new KesselWorkspaceResolver(rbacClientConfig(false), null);

    assertEquals("workspace-org-1", resolver.getDefaultWorkspaceId("org-1"));
    assertEquals("workspace-org-1", resolver.getDefaultWorkspaceId("org-1"));
    assertEquals("workspace-org-2", resolver.getDefaultWorkspaceId("org-2"));
    fetchWorkspace.verify(
        () ->
            FetchWorkspace.fetchDefaultWorkspace(
                eq(RBAC_BASE_URL), eq("org-1"), isNull(AuthRequest.class), any(HttpClient.class)),
        times(1));
    fetchWorkspace.verify(
        () ->
            FetchWorkspace.fetchDefaultWorkspace(
                eq(RBAC_BASE_URL), eq("org-2"), isNull(AuthRequest.class), any(HttpClient.class)),
        times(1));
  }

  @Test
  void forwardsBearerAuthenticationToFetchWorkspace() {
    var workspace = workspace("workspace-org-1");
    var authRequest = new AtomicReference<AuthRequest>();
    fetchWorkspace
        .when(() ->
            FetchWorkspace.fetchDefaultWorkspace(
                eq(RBAC_BASE_URL), eq("org-1"), any(AuthRequest.class), any(HttpClient.class)))
        .thenAnswer(invocation -> {
          authRequest.set(invocation.getArgument(2));
          return workspace;
        });
    var resolver = new KesselWorkspaceResolver(rbacClientConfig(true), TOKEN_PROVIDER);

    assertEquals("workspace-org-1", resolver.getDefaultWorkspaceId("org-1"));

    var request = HttpRequest.newBuilder(URI.create(RBAC_BASE_URL));
    authRequest.get().configureRequest(request);
    assertEquals(
        "Bearer test-token", request.build().headers().firstValue("Authorization").orElseThrow());
  }

  @Test
  void rejectsHttpEndpointWhenAuthenticated() {
    var resolver =
        new KesselWorkspaceResolver(rbacClientConfig(true, "http://rbac.example"), TOKEN_PROVIDER);

    var exception =
        assertThrows(RuntimeException.class, () -> resolver.getDefaultWorkspaceId("org-1"));

    assertEquals("Failed to fetch default workspace for orgId=org-1", exception.getMessage());
    assertEquals(
        "Authenticated client 'RBAC workspace lookup' " + "requires an HTTPS endpoint",
        exception.getCause().getMessage());
  }

  @Test
  void wrapsWorkspaceLookupFailures() throws Exception {
    fetchWorkspace
        .when(() ->
            FetchWorkspace.fetchDefaultWorkspace(
                eq(RBAC_BASE_URL), eq("org-1"), isNull(AuthRequest.class), any(HttpClient.class)))
        .thenThrow(new IOException("RBAC unavailable"));
    var resolver = new KesselWorkspaceResolver(rbacClientConfig(false), null);

    var exception =
        assertThrows(RuntimeException.class, () -> resolver.getDefaultWorkspaceId("org-1"));

    assertEquals("Failed to fetch default workspace for orgId=org-1", exception.getMessage());
  }

  private static RbacClientConfig rbacClientConfig(boolean authenticated) {
    return rbacClientConfig(authenticated, RBAC_BASE_URL);
  }

  private static RbacClientConfig rbacClientConfig(boolean authenticated, String uri) {
    return RbacClientConfig.builder()
        .name("rbac-service")
        .uri(uri)
        .authenticated(authenticated)
        .build();
  }

  private static Workspace workspace(String id) {
    Workspace workspace = mock(Workspace.class);
    when(workspace.getId()).thenReturn(id);
    return workspace;
  }
}
