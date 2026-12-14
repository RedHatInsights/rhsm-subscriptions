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

import static com.redhat.swatch.clients.utils.ClientUtils.requireHttpsEndpoint;

import com.redhat.swatch.clients.ClientProxy;
import com.redhat.swatch.clients.TokenProvider;
import com.redhat.swatch.clients.rbac.RbacClientConfig;
import java.net.http.HttpClient;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.project_kessel.api.auth.AuthRequest;
import org.project_kessel.api.rbac.v2.FetchWorkspace;

@Slf4j
public class KesselWorkspaceResolver implements WorkspaceResolver {

  private final RbacClientConfig rbacConfig;
  private final TokenProvider tokenProvider;
  private final ClientProxy<HttpClient> workspaceHttpClientProxy;
  private final ConcurrentHashMap<String, String> workspaceCache = new ConcurrentHashMap<>();

  public KesselWorkspaceResolver(RbacClientConfig rbacClientConfig, TokenProvider tokenProvider) {
    this.rbacConfig = Objects.requireNonNull(rbacClientConfig, "rbacClientConfig");
    this.tokenProvider = tokenProvider;
    this.workspaceHttpClientProxy = new ClientProxy<>(rbacConfig, ClientProxy::buildJdkHttpClient);
  }

  @Override
  public String getDefaultWorkspaceId(String orgId) {
    return workspaceCache.computeIfAbsent(orgId, this::fetchDefaultWorkspaceId);
  }

  private String fetchDefaultWorkspaceId(String orgId) {
    try {
      AuthRequest authRequest = null;
      if (rbacConfig.isAuthenticated()) {
        requireHttpsEndpoint("RBAC workspace lookup", rbacConfig.getUri());
        if (tokenProvider == null) {
          throw new IllegalStateException(
              "RBAC client is authenticated but no token provider is " + "configured");
        }
        authRequest = new TokenProviderAuthRequest(tokenProvider);
      }
      var workspaceId =
          FetchWorkspace.fetchDefaultWorkspace(
                  rbacConfig.getUri(), orgId, authRequest, workspaceHttpClientProxy.client())
              .getId();
      log.info("Fetched default workspace for orgId={}: id={}", orgId, workspaceId);
      return workspaceId;
    } catch (Exception e) {
      throw new RuntimeException("Failed to fetch default workspace for orgId=" + orgId, e);
    }
  }
}
