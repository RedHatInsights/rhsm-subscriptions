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
package com.redhat.swatch.hbi.events.repository;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class HbiHostRelationshipRepository
    implements PanacheRepositoryBase<HbiHostRelationship, UUID> {

  public Optional<HbiHostRelationship> findByOrgIdAndInventoryId(String orgId, UUID inventoryId) {
    return find("orgId=?1 and inventoryId=?2", orgId, inventoryId).firstResultOptional();
  }

  /**
   * Acquires pessimistic write locks on the relationships with the given inventory IDs, in
   * canonical order (by row id), so that concurrent transactions updating overlapping sets of
   * relationships acquire the row locks in a consistent order and cannot deadlock. Inventory IDs
   * without an existing relationship are ignored.
   *
   * @param inventoryIds the inventory IDs of the relationships to lock.
   */
  public void lockByInventoryIds(Collection<UUID> inventoryIds) {
    if (inventoryIds.isEmpty()) {
      return;
    }
    find("inventoryId in ?1 order by id", inventoryIds)
        .withLock(LockModeType.PESSIMISTIC_WRITE)
        .list();
  }

  public long guestCount(String orgId, String hypervisorUuid) {
    if (Objects.isNull(hypervisorUuid) || hypervisorUuid.isBlank()) {
      return 0;
    }
    return count("orgId=?1 and hypervisorUuid=?2", orgId, hypervisorUuid);
  }

  public List<HbiHostRelationship> findUnmappedGuests(String orgId, String hypervisorUuid) {
    return findGuests(orgId, hypervisorUuid, true);
  }

  public List<HbiHostRelationship> findMappedGuests(String orgId, String hypervisorUuid) {
    return findGuests(orgId, hypervisorUuid, false);
  }

  public Optional<HbiHostRelationship> findByOrgIdAndSubscriptionManagerId(
      String orgId, String subscriptionManagerId) {
    if (Objects.isNull(subscriptionManagerId) || subscriptionManagerId.isBlank()) {
      return Optional.empty();
    }
    return find("orgId=?1 and subscriptionManagerId=?2", orgId, subscriptionManagerId)
        .firstResultOptional();
  }

  public long deleteByInventoryId(UUID inventoryId) {
    return delete("inventoryId=?1", inventoryId);
  }

  private List<HbiHostRelationship> findGuests(
      String orgId, String hypervisorUuid, boolean isUnmappedGuest) {
    if (Objects.isNull(hypervisorUuid) || hypervisorUuid.isBlank()) {
      return List.of();
    }
    return list(
        "orgId=?1 and hypervisorUuid=?2 and isUnmappedGuest=?3",
        orgId,
        hypervisorUuid,
        isUnmappedGuest);
  }
}
