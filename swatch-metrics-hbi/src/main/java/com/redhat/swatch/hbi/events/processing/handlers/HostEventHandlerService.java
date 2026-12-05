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
package com.redhat.swatch.hbi.events.processing.handlers;

import static com.redhat.swatch.hbi.events.HbiEventConstants.EVENT_SERVICE_TYPE;
import static com.redhat.swatch.hbi.events.HbiEventConstants.EVENT_SOURCE;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.redhat.swatch.hbi.events.dtos.hbi.HbiHost;
import com.redhat.swatch.hbi.events.dtos.hbi.HbiHostCreateUpdateEvent;
import com.redhat.swatch.hbi.events.exception.UnrecoverableMessageProcessingException;
import com.redhat.swatch.hbi.events.normalization.FactNormalizer;
import com.redhat.swatch.hbi.events.normalization.Host;
import com.redhat.swatch.hbi.events.normalization.MeasurementNormalizer;
import com.redhat.swatch.hbi.events.normalization.NormalizedEventType;
import com.redhat.swatch.hbi.events.normalization.NormalizedFacts;
import com.redhat.swatch.hbi.events.normalization.NormalizedMeasurements;
import com.redhat.swatch.hbi.events.repository.HbiHostRelationship;
import com.redhat.swatch.hbi.events.services.HbiHostRelationshipService;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.candlepin.clock.ApplicationClock;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.Event.Sla;
import org.candlepin.subscriptions.json.Event.Usage;
import org.candlepin.subscriptions.json.Measurement;

@AllArgsConstructor
@ApplicationScoped
public class HostEventHandlerService {

  private final ApplicationClock clock;
  private final FactNormalizer factNormalizer;
  private final MeasurementNormalizer measurementNormalizer;
  private final HbiHostRelationshipService relationshipService;
  private final ObjectMapper objectMapper;

  /**
   * Refresh a host's measurements and create a new Event representing these changes.
   *
   * @param eventType the type marker for this event.
   * @param hostRelationship the unmapped guests hypervisor relationship.
   * @param refreshTimestamp the timestamp for the new swatch event.
   * @return a new Event representing the host's new state.
   */
  private Event refreshHost(
      NormalizedEventType eventType,
      HbiHostRelationship hostRelationship,
      OffsetDateTime refreshTimestamp) {
    try {
      Host host =
          new Host(objectMapper.readValue(hostRelationship.getLatestHbiEventData(), HbiHost.class));
      NormalizedFacts facts = factNormalizer.normalize(host);
      Event event = buildEvent(eventType, facts, host, refreshTimestamp);
      relationshipService.processHost(
          facts.getOrgId(),
          facts.getInventoryId(),
          facts.getSubscriptionManagerId(),
          facts.getHypervisorUuid(),
          facts.isUnmappedGuest(),
          hostRelationship.getLatestHbiEventData());
      return event;
    } catch (JsonProcessingException e) {
      throw new UnrecoverableMessageProcessingException(
          "Unable to serialize host data from HBI host.", e);
    }
  }

  public List<Event> updateHostRelationshipAndAllDependants(
      Host targetHost, HbiHostCreateUpdateEvent originalHbiEvent, OffsetDateTime eventTimestamp) {
    NormalizedFacts facts = factNormalizer.normalize(targetHost);

    // Resolve the dependant relationships before performing any updates.
    List<HbiHostRelationship> dependants = dependantRelationships(facts);

    // Lock every relationship this event will update, in canonical order, before applying
    // any updates. An event for a hypervisor and a concurrent event for one of its guests
    // update the same rows in opposite orders; locking all affected rows upfront in a
    // consistent order prevents those transactions from deadlocking on
    // hbi_host_relationship row locks.
    lockRelationshipsForUpdate(facts.getInventoryId(), dependants);

    // The updates themselves are applied target-first: dependant refreshes re-read
    // relationship state (e.g. guest counts, hypervisor lookups) that must reflect the
    // target's update, so the update order cannot be changed.
    List<Event> toSend = new ArrayList<>();
    // Need to update the host relationship always.
    toSend.add(updateHostRelationship(facts, targetHost, originalHbiEvent, eventTimestamp));

    // Update the dependant relationships based on what type of host it is.
    dependants.forEach(dependant ->
        toSend.add(refreshHost(NormalizedEventType.INSTANCE_UPDATED, dependant, eventTimestamp)));
    return toSend;
  }

  /**
   * Resolves the relationships that depend on the target host: the unmapped guests when the target
   * is a hypervisor, or the hypervisor when the target is a mapped guest.
   *
   * @param facts the normalized facts of the target host.
   * @return the dependant relationships, in no particular order; empty if none.
   */
  private List<HbiHostRelationship> dependantRelationships(NormalizedFacts facts) {
    if (facts.isHypervisor()) {
      // Incoming event was for a hypervisor. Update all existing guest relationships
      // for this host so that the mapped/unmapped status of the guests change.
      return relationshipService.getUnmappedGuests(
          facts.getOrgId(), facts.getSubscriptionManagerId());
    }
    if (facts.isGuest() && !facts.isUnmappedGuest()) {
      // Incoming event was for a mapped guest. Update the hypervisor relationship
      // so that any applicable changes are sent via the swatch event.
      return relationshipService
          .findHypervisor(facts.getOrgId(), facts.getHypervisorUuid())
          .stream()
          .toList();
    }
    return List.of();
  }

  /**
   * Acquires pessimistic locks on all relationships the event will update or delete, in canonical
   * order (ordered by row id), so that concurrent transactions touching overlapping sets of rows
   * acquire the row locks in the same order and cannot deadlock. Rows that do not exist yet (e.g. a
   * relationship for a host seen for the first time) are simply not locked.
   */
  private void lockRelationshipsForUpdate(
      UUID targetInventoryId, List<HbiHostRelationship> dependants) {
    Set<UUID> inventoryIds = new HashSet<>();
    if (targetInventoryId != null) {
      inventoryIds.add(targetInventoryId);
    }
    dependants.forEach(dependant -> inventoryIds.add(dependant.getInventoryId()));
    relationshipService.lockRelationships(inventoryIds);
  }

  /**
   * Updates the target host's current relationship, or creates a new one if it does not exist.
   *
   * @param facts the normalized facts of the target host.
   * @param targetHost the target HBI host data from the HBI event.
   * @param hbiHostEvent the host event that triggered the update.
   * @param eventTimestamp the originating event timestamp.
   * @return a new swatch event representing the changes to the host.
   */
  private Event updateHostRelationship(
      NormalizedFacts facts,
      Host targetHost,
      HbiHostCreateUpdateEvent hbiHostEvent,
      OffsetDateTime eventTimestamp) {
    try {
      // TODO Can the Host event be omitted?
      relationshipService.processHost(
          facts.getOrgId(),
          facts.getInventoryId(),
          facts.getSubscriptionManagerId(),
          facts.getHypervisorUuid(),
          facts.isUnmappedGuest(),
          objectMapper.writeValueAsString(hbiHostEvent.getHost()));
    } catch (JsonProcessingException e) {
      throw new UnrecoverableMessageProcessingException(
          "Unable to serialize host data from HBI host.", e);
    }

    return buildEvent(NormalizedEventType.from(hbiHostEvent), facts, targetHost, eventTimestamp);
  }

  public Event createDeleteHostEvent(
      HbiHostRelationship deletedHostRelationship, OffsetDateTime deleteTimestamp) {
    Host host;
    try {
      host =
          new Host(
              objectMapper.readValue(
                  deletedHostRelationship.getLatestHbiEventData(), HbiHost.class));
    } catch (Exception e) {
      throw new UnrecoverableMessageProcessingException(
          "Unable to serialize host data from HBI host.", e);
    }

    NormalizedFacts facts = factNormalizer.normalize(host);
    return buildEvent(NormalizedEventType.INSTANCE_DELETED, facts, host, deleteTimestamp);
  }

  /**
   * Deletes the relationship for the given host and updates all dependant relationships, returning
   * the events representing the resulting host changes. If no relationship exists for the host
   * (never seen by this service), an empty list is returned.
   *
   * @param orgId the org ID of the host being deleted.
   * @param inventoryId the inventory ID of the host being deleted.
   * @param deleteTimestamp the timestamp of the originating delete event.
   * @return the swatch events representing the deletion and any dependant changes; empty if no
   *     relationship existed for the host.
   */
  public List<Event> deleteHostRelationshipAndAllDependants(
      String orgId, UUID inventoryId, OffsetDateTime deleteTimestamp) {
    Optional<HbiHostRelationship> toDelete =
        relationshipService.findRelationship(orgId, inventoryId);
    if (toDelete.isEmpty()) {
      return List.of();
    }
    HbiHostRelationship target = toDelete.get();

    // Resolve the dependant relationships before performing any updates.
    List<HbiHostRelationship> dependants = deleteDependantRelationships(target);

    // Lock every relationship this event will update or delete, in canonical order, before
    // applying any changes; see updateHostRelationshipAndAllDependants for the rationale.
    lockRelationshipsForUpdate(target.getInventoryId(), dependants);

    // The delete is applied before the dependant refreshes: the refreshes re-read relationship
    // state (e.g. guest counts, hypervisor lookups) that must reflect the deletion, so the
    // order cannot be changed.
    List<Event> toSend = new ArrayList<>();
    relationshipService.deleteRelationship(target);
    // Add an event to notify that the host instance has been deleted.
    toSend.add(createDeleteHostEvent(target, deleteTimestamp));

    // Update the dependant relationships based on what type of host was deleted.
    dependants.forEach(dependant ->
        toSend.add(refreshHost(NormalizedEventType.INSTANCE_UPDATED, dependant, deleteTimestamp)));
    return toSend;
  }

  /**
   * Resolves the relationships that depend on the host being deleted: the mapped guests when the
   * deleted host is a hypervisor, or the hypervisor when the deleted host is a guest.
   *
   * @param deleted the relationship of the host being deleted.
   * @return the dependant relationships, in no particular order; empty if none.
   */
  private List<HbiHostRelationship> deleteDependantRelationships(HbiHostRelationship deleted) {
    if (StringUtils.isBlank(deleted.getHypervisorUuid())) {
      // The deleted host was a hypervisor. Update any mapped guest relationships that are still
      // associated with this hypervisor and may not yet be deleted.
      return relationshipService.getMappedGuests(
          deleted.getOrgId(), deleted.getSubscriptionManagerId());
    }
    // The deleted host was a guest. Update the associated hypervisor if it exists.
    return relationshipService
        .findHypervisor(deleted.getOrgId(), deleted.getHypervisorUuid())
        .stream()
        .toList();
  }

  protected Event buildEvent(
      NormalizedEventType eventType,
      NormalizedFacts facts,
      Host hbiHost,
      OffsetDateTime eventTimestamp) {

    NormalizedMeasurements measurements =
        measurementNormalizer.getMeasurements(
            facts,
            hbiHost.getSystemProfileFacts(),
            hbiHost.getRhsmFacts(),
            facts.getProductTags(),
            facts.isHypervisor(),
            facts.isUnmappedGuest());

    return buildMinimalEvent(
            eventType,
            facts.getOrgId(),
            facts.getInventoryId(),
            facts.getInstanceId(),
            facts.getInsightsId(),
            eventTimestamp)
        .withInstanceId(facts.getInstanceId())
        .withSubscriptionManagerId(Optional.ofNullable(facts.getSubscriptionManagerId()))
        .withDisplayName(Optional.ofNullable(facts.getDisplayName()))
        .withSla(Objects.nonNull(facts.getSla()) ? Sla.fromValue(facts.getSla()) : null)
        .withUsage(Objects.nonNull(facts.getUsage()) ? Usage.fromValue(facts.getUsage()) : null)
        .withConversion(facts.is3rdPartyMigrated())
        .withHypervisorUuid(Optional.ofNullable(facts.getHypervisorUuid()))
        .withCloudProvider(facts.getCloudProvider())
        .withHardwareType(facts.getHardwareType())
        .withProductIds(facts.getProductIds().stream().toList())
        .withProductTag(facts.getProductTags())
        .withMeasurements(convertMeasurements(measurements))
        .withIsVirtual(facts.isVirtual())
        .withIsUnmappedGuest(facts.isUnmappedGuest())
        .withIsHypervisor(facts.isHypervisor())
        .withLastSeen(facts.getLastSeen());
  }

  protected Event buildMinimalEvent(
      NormalizedEventType eventType,
      String orgId,
      UUID inventoryId,
      String instanceId,
      String insightsId,
      OffsetDateTime timestamp) {
    OffsetDateTime eventTimestamp = clock.startOfHour(timestamp);
    return new Event()
        .withServiceType(EVENT_SERVICE_TYPE)
        .withEventSource(EVENT_SOURCE)
        .withEventType(eventType.toString())
        .withTimestamp(eventTimestamp)
        .withExpiration(Optional.of(eventTimestamp.plusHours(1)))
        .withOrgId(orgId)
        .withInventoryId(
            Optional.ofNullable(Objects.nonNull(inventoryId) ? inventoryId.toString() : null))
        .withInstanceId(instanceId)
        .withInsightsId(Optional.ofNullable(insightsId));
  }

  private List<Measurement> convertMeasurements(NormalizedMeasurements measurements) {
    List<Measurement> applicableMeasurements = new ArrayList<>();
    measurements
        .getCores()
        .ifPresent(cores ->
            applicableMeasurements.add(
                new Measurement().withMetricId("cores").withValue(Double.valueOf(cores))));
    measurements
        .getSockets()
        .ifPresent(sockets ->
            applicableMeasurements.add(
                new Measurement().withMetricId("sockets").withValue(Double.valueOf(sockets))));
    return applicableMeasurements;
  }
}
