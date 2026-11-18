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

import com.redhat.swatch.kessel.KesselApi;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;

/**
 * Service facade around the shared {@link KesselApi} that resolves principals and delegates
 * authorization checks.
 */
@Slf4j
public class KesselAuthorizationService {

  private final KesselApi client;

  public KesselAuthorizationService(KesselApi client) {
    this.client = Objects.requireNonNull(client, "client");
  }

  public boolean checkAccess(RhIdentityPrincipal principal, String permission) {
    var subjectId = KesselPrincipalIds.fromRhIdentityPrincipal(principal);
    if (subjectId.isEmpty()) {
      log.warn(
          "Cannot determine Kessel principal id for identity type={} orgId={}; denying access",
          principal.getIdentity().getType(),
          principal.getIdentity().getOrgId());
      return false;
    }
    return client.checkAccess(subjectId.get(), permission, principal.getIdentity().getOrgId());
  }

  public List<String> getPermissions(RhIdentityPrincipal principal) {
    var subjectId = KesselPrincipalIds.fromRhIdentityPrincipal(principal);
    if (subjectId.isEmpty()) {
      log.warn(
          "Cannot determine Kessel principal id for identity type={} orgId={}; denying access",
          principal.getIdentity().getType(),
          principal.getIdentity().getOrgId());
      return List.of();
    }
    var granted = client.getPermissions(subjectId.get(), principal.getIdentity().getOrgId());
    log.debug(
        "Kessel permissions for orgId={}: granted={}", principal.getIdentity().getOrgId(), granted);
    return granted;
  }
}
