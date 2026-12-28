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
package com.redhat.swatch.hbi.events.ct.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.redhat.swatch.component.tests.api.MessageValidator;
import com.redhat.swatch.component.tests.api.SwatchDatabase;
import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.api.db.DatabaseService;
import com.redhat.swatch.component.tests.api.hbi.HostTemplates;
import com.redhat.swatch.component.tests.utils.AwaitilitySettings;
import com.redhat.swatch.component.tests.utils.AwaitilityUtils;
import com.redhat.swatch.component.tests.utils.Topics;
import com.redhat.swatch.hbi.events.ct.utils.HbiEventHelper;
import com.redhat.swatch.hbi.events.dtos.hbi.HbiHostCreateUpdateEvent;
import com.redhat.swatch.hbi.events.dtos.hbi.HbiHostDeleteEvent;
import com.redhat.swatch.hbi.events.normalization.NormalizedEventType;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

/**
 * Verifies the rekeying pipeline: HBI host events published to the inventory topic are rekeyed by
 * org_id onto {@link Topics#HBI_EVENT_ORG_ID}, consumed from there, and the resulting SWatch events
 * are persisted to the {@code hbi_event_outbox} table.
 */
class MetricsHbiRekeyComponentTest extends BaseSMHBIComponentTest {

  @SwatchDatabase static DatabaseService swatchDatabase = new DatabaseService();

  static {
    // Observe the rekeyed events as they pass through the org_id-keyed topic.
    kafkaBridge.subscribeToTopic(Topics.HBI_EVENT_ORG_ID);
  }

  @TestPlanName("metrics-hbi-rekey-TC001")
  @ParameterizedTest
  @CsvSource({"created, INSTANCE_CREATED", "updated, INSTANCE_UPDATED"})
  void shouldRekeyHostEventByOrgIdAndPersistToOutbox(
      String hbiEventType, NormalizedEventType expectedEventType) {
    // Given: A physical RHEL for x86 host reported by conduit
    HbiHostCreateUpdateEvent hbiEvent = createEvent(hbiEventType);
    String instanceId = hbiEvent.getHost().getId().toString();

    // When: The event is published to the HBI inventory topic
    hostEvents.publish(hbiEvent);

    // Then: The event is forwarded to the org_id-keyed topic, keyed by org id, payload unmodified
    JsonNode rekeyed = waitForRekeyedEvent(instanceId);
    assertEquals(orgId, rekeyed.path("host").path("org_id").asString());
    assertEquals(hbiEventType, rekeyed.path("type").asString());

    // And: The resulting SWatch event reaches the outbox table
    assertOutboxContainsEvent(instanceId, expectedEventType.toString());
  }

  @TestPlanName("metrics-hbi-rekey-TC002")
  @ParameterizedTest
  @CsvSource({"created, INSTANCE_CREATED", "updated, INSTANCE_UPDATED"})
  void shouldRekeyMultipleHostEventsOfTheSameOrgByOrgId(
      String hbiEventType, NormalizedEventType expectedEventType) {
    // Given: two hosts in the same org
    HbiHostCreateUpdateEvent firstEvent = createEvent(hbiEventType);
    HbiHostCreateUpdateEvent secondEvent = createEvent(hbiEventType);

    // When: both events are published to the HBI inventory topic
    hostEvents.publish(firstEvent);
    hostEvents.publish(secondEvent);

    // Then: both events appear on the org_id-keyed topic with the same (org id) key
    String firstInstanceId = firstEvent.getHost().getId().toString();
    String secondInstanceId = secondEvent.getHost().getId().toString();
    waitForRekeyedEvent(firstInstanceId);
    waitForRekeyedEvent(secondInstanceId);

    // And: both SWatch events reach the outbox table
    assertOutboxContainsEvent(firstInstanceId, expectedEventType.toString());
    assertOutboxContainsEvent(secondInstanceId, expectedEventType.toString());
  }

  @TestPlanName("metrics-hbi-rekey-TC003")
  @Test
  void shouldRekeyDeleteEventByOrgIdAndPersistToOutbox() {
    // Given: A delete event for a host that was never seen before
    String hostId = UUID.randomUUID().toString();
    HbiHostDeleteEvent deleteEvent =
        HbiEventHelper.getDeletedHostEvent(
            hostId, orgId, UUID.randomUUID().toString(), OffsetDateTime.now(ZoneOffset.UTC));

    // When: The delete event is published to the HBI inventory topic
    kafkaBridge.produceKafkaMessage(Topics.HBI_EVENT_IN, deleteEvent);

    // Then: The event is forwarded to the org_id-keyed topic, keyed by org id, payload unmodified
    JsonNode rekeyed = waitForRekeyedEvent(hostId);
    assertEquals(orgId, rekeyed.path("org_id").asString());
    assertEquals("delete", rekeyed.path("type").asString());

    // And: The resulting SWatch event reaches the outbox table
    assertOutboxContainsEvent(hostId, NormalizedEventType.INSTANCE_DELETED.toString());
  }

  private HbiHostCreateUpdateEvent createEvent(String hbiEventType) {
    return hostEvents
        .createHost(orgId)
        .apply(HostTemplates.conduitPhysicalRhelSelfSupportDevTest(2, 4))
        .toEvent()
        .type(hbiEventType)
        .timestamp(OffsetDateTime.now(ZoneOffset.UTC))
        .buildCreateUpdate();
  }

  /**
   * Waits for the HBI event of the given host to appear on the org_id-keyed topic and asserts it
   * was rekeyed with the org id as its Kafka key.
   */
  private JsonNode waitForRekeyedEvent(String instanceId) {
    List<JsonNode> messages =
        kafkaBridge.waitForKafkaMessage(
            Topics.HBI_EVENT_ORG_ID,
            // Created/updated events carry the host id under "host.id"; delete events carry it
            // at the root. Both must be rekeyed with the org id as the Kafka key.
            new MessageValidator<>(
                (key, value) ->
                    orgId.equals(key)
                        && (instanceId.equals(value.path("host").path("id").asString())
                            || instanceId.equals(value.path("id").asString())),
                String.class,
                JsonNode.class),
            1,
            AwaitilitySettings.defaults()
                .timeoutMessage(
                    "Expected HBI event for host %s (org %s) to be rekeyed by org id onto topic %s",
                    instanceId, orgId, Topics.HBI_EVENT_ORG_ID));
    assertEquals(1, messages.size(), "Expected exactly 1 rekeyed event");
    return messages.getFirst();
  }

  /** Asserts that a SWatch event of the given type was persisted to the outbox table. */
  private void assertOutboxContainsEvent(String instanceId, String expectedEventType) {
    AwaitilityUtils.untilIsTrue(
        () -> !fetchOutboxEventTypes(instanceId).isEmpty(),
        AwaitilitySettings.defaults()
            .timeoutMessage(
                "Expected an outbox record for host %s (org %s) in the hbi_event_outbox table",
                instanceId, orgId));
    List<String> eventTypes = fetchOutboxEventTypes(instanceId);
    assertEquals(1, eventTypes.size(), "Expected exactly 1 outbox record for the host");
    assertEquals(
        expectedEventType,
        eventTypes.getFirst(),
        "Unexpected SWatch event type persisted to the outbox");
  }

  /**
   * Fetches the SWatch event types currently persisted in the outbox table for the given host of
   * the current org.
   */
  private List<String> fetchOutboxEventTypes(String instanceId) {
    List<String> eventTypes = new ArrayList<>();
    swatchDatabase.executeInTransaction(context -> {
      try (var statement =
          context
              .getConnection()
              .prepareStatement(
                  """
                  SELECT swatch_event_json ->> 'event_type'
                  FROM hbi_event_outbox
                  WHERE org_id = ?
                    AND swatch_event_json ->> 'instance_id' = ?
                  """)) {
        statement.setString(1, orgId);
        statement.setString(2, instanceId);
        try (var resultSet = statement.executeQuery()) {
          while (resultSet.next()) {
            eventTypes.add(resultSet.getString(1));
          }
        }
      }
    });
    return eventTypes;
  }
}
