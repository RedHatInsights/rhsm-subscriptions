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
package org.candlepin.subscriptions.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.Measurement;
import org.candlepin.subscriptions.json.UsageEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EventToUsageEventMapperTest {

  private EventToUsageEventMapper mapper;
  private static final String SOCKETS = "Sockets";
  private static final String CORES = "Cores";
  private static final String INSTANCE_HOURS = "Instance-hours";
  private static final String RHEL_FOR_X86 = "RHEL for x86";
  private static final String OPENSHIFT_DEDICATED_METRICS = "openshift-dedicated-metrics";
  private static final String RHEL_WORKSTATION = "RHEL Workstation";
  private static final String TEST_ORG_ID = "test-org-id";
  private static final String RHEL_SYSTEM = "RHEL System";
  private static final String OPEN_SHIFT_SERVICE_TYPE = "OpenShift Cluster";

  @BeforeEach
  void setup() {
    mapper = new EventToUsageEventMapper();
  }

  @Test
  void testEventWithProductTagInMeasurementsMapToUsageEvent() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(2, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());

    org.candlepin.subscriptions.json.Measurement coresResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> CORES.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(2.0, coresResult.getValue());
    assertEquals(RHEL_FOR_X86, coresResult.getProductTag());
  }

  @Test
  void testEventWithTopLevelProductTagCreatesCartesianProduct() {
    //  - Given: Event with top-level product_tag array + measurements without product_tag
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));
    event.setProductTag(Set.of(RHEL_FOR_X86, RHEL_WORKSTATION));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    //  When event record is mapped to an usageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    //   - Expected: UsageEvent with Cartesian product (2 tags × 2 measurements = 4 UsageEvent
    // measurements)
    assertNotNull(usageEvent);
    assertEquals(
        4,
        usageEvent.getMeasurements().size(),
        "Should have 4 measurements (2 products tags * 2 measurements)");

    // Rhel for x86 x Sockets
    assertTrue(
        usageEvent.getMeasurements().stream()
            .anyMatch(m ->
                SOCKETS.equals(m.getMetricId())
                    && RHEL_FOR_X86.equals(m.getProductTag())
                    && m.getValue() == 4));
    // Rhel for x86 x Cores
    assertTrue(
        usageEvent.getMeasurements().stream()
            .anyMatch(m ->
                CORES.equals(m.getMetricId())
                    && RHEL_FOR_X86.equals(m.getProductTag())
                    && m.getValue() == 2));
    // Rhel Workstation x Sockets
    assertTrue(
        usageEvent.getMeasurements().stream()
            .anyMatch(m ->
                SOCKETS.equals(m.getMetricId())
                    && RHEL_WORKSTATION.equals(m.getProductTag())
                    && m.getValue() == 4));
    // Rhel Workstation X Cores
    assertTrue(
        usageEvent.getMeasurements().stream()
            .anyMatch(m ->
                CORES.equals(m.getMetricId())
                    && RHEL_WORKSTATION.equals(m.getProductTag())
                    && m.getValue() == 2));
  }

  @Test
  void testEventWithSingleTopLevelProductTagAndSingleProduct() {
    //  - Given: Event with top-level product_tag and a single measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));
    event.setProductTag(Set.of(RHEL_FOR_X86));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);

    event.setMeasurements(List.of(socketsMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    //  When event record is mapped to an usageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the Usage event should have exactly 1 measurement
    assertNotNull(usageEvent);
    assertEquals(1, usageEvent.getMeasurements().size(), "Should have exactly 1 measurement");

    org.candlepin.subscriptions.json.Measurement result = usageEvent.getMeasurements().getFirst();
    assertEquals(SOCKETS, result.getMetricId());
    assertEquals(RHEL_FOR_X86, result.getProductTag());
    assertEquals(4.0, result.getValue());
  }

  @Test
  void testEventWithNoProductTagReturnsNull() {
    //  - Given: Event with NO product_tag
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);

    event.setMeasurements(List.of(socketsMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    //  When event record is mapped to an usageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the Usage event should have exactly 1 measurement
    assertNull(usageEvent, "Should return a null when event has no productTag");
  }

  @Test
  void testEventWithEmptyMeasurementsReturnsNull() {
    //  - Given: Event with NO Measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));
    event.setProductTag(Set.of(RHEL_FOR_X86));

    event.setMeasurements(List.of());

    EventRecord eventRecord = new EventRecord(event);

    //  When event record is mapped to an usageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the Usage event should have exactly 1 measurement
    assertNull(usageEvent, "Should return a null when event has no measurements");
  }

  @Test
  void testEventWithNullMeasurementsReturnsNull() {
    //  - Given: Event with a NULL Measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));
    event.setProductTag(Set.of(RHEL_FOR_X86));

    event.setMeasurements(null);

    EventRecord eventRecord = new EventRecord(event);

    //  When event record is mapped to an usageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the Usage event should have exactly 1 measurement
    assertNull(usageEvent, "Should return a null when event has a null measurements");
  }

  @Test
  void testEventWithNullDisplayNameMapsSuccessfully() {
    // Given: I have an event with a product tag inside the measurements but with a null display
    // name
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(null);

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertNull(usageEvent.getTargetHost().getDisplayName(), "Display name should be null");

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(1, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());
  }

  @Test
  void testEventWithEmptyOptionalDisplayNameMapsSuccessfully() {
    // Given: I have an event with a product tag inside the measurements but with a null display
    // name
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.empty());

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertNull(usageEvent.getTargetHost().getDisplayName(), "Display name should be null");

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(1, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());
  }

  @Test
  void testUsesEventRecordIdWhenAvailable() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);
    UUID savedRecordId = UUID.randomUUID();
    eventRecord.setEventId(savedRecordId);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);

    assertEquals(
        savedRecordId.toString(),
        usageEvent.getEventRecordId(),
        "Should use EventRecord ID when available");

    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(2, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());

    org.candlepin.subscriptions.json.Measurement coresResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> CORES.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(2.0, coresResult.getValue());
    assertEquals(RHEL_FOR_X86, coresResult.getProductTag());
  }

  @Test
  void testServiceTypeAndOrgIdMappedCorrectly() {
    // Given: Event with specific orgId and serviceType
    Event event = new Event();
    event.setOrgId("org-12345");
    event.setServiceType("Custom Service Type");
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement));
    EventRecord eventRecord = new EventRecord(event);

    // When: Map to UsageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then: OrgId and ServiceType should be preserved
    assertNotNull(usageEvent);
    assertEquals("org-12345", usageEvent.getOrgId());
    assertEquals("Custom Service Type", usageEvent.getServiceType());
  }

  @Test
  void testUsesEventIdWhenRecordNotSavedToDatabase() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    // not saved to the db so the Id is null
    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals(
        event.getEventId().toString(),
        usageEvent.getEventRecordId(),
        "Should use Event's eventId when EventRecord ID is null");
  }

  @Test
  void testEventRecordIdNullWhenBothIdsNull() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    // Not setting the Event Id so it should be null
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    // not saved to the db so the Id is null
    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertNull(usageEvent.getEventRecordId(), "The Event Record Id Should be null");
  }

  @Test
  void testNullMeasurementValueIsSkipped() {
    // Given: I have an event with a measurement that has a null value (data quality issue)
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(null); // null value - should be skipped
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should be created but measurements with null values are skipped
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());

    // The null-valued measurement should have been skipped, resulting in empty measurements
    assertEquals(
        0,
        usageEvent.getMeasurements().size(),
        "Measurements with null values should be skipped to surface data quality issues");
  }

  @Test
  void testNegativeMeasurementValuePreserved() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(-5.0);
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(1, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement coresResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> CORES.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(-5.0, coresResult.getValue());
    assertEquals(RHEL_FOR_X86, coresResult.getProductTag());
  }

  @Test
  void testEventWithMixedProductTagsPrefersMeasurementLevel() {
    // Given: Event with BOTH top-level product_tag AND measurement-level product_tags
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    // Top-level product_tag (should be IGNORED)
    event.setProductTag(Set.of(RHEL_WORKSTATION));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86); // Measurement-level tag

    event.setMeasurements(List.of(socketsMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When: Map to UsageEvent
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then: Should use measurement-level product_tag, NOT top-level
    assertNotNull(usageEvent);
    assertEquals(
        1,
        usageEvent.getMeasurements().size(),
        "Should have 1 measurement (not Cartesian product)");

    org.candlepin.subscriptions.json.Measurement result = usageEvent.getMeasurements().getFirst();
    assertEquals(
        RHEL_FOR_X86,
        result.getProductTag(),
        "Should use measurement-level product_tag, ignoring top-level");
    assertEquals(SOCKETS, result.getMetricId());
    assertEquals(4.0, result.getValue());
  }

  @Test
  void testEventWithSomeMeasurementsHavingProductTags() {
    // Given: I have an event with a product tag inside the measurementsn but another meausurement
    // that does not have a product tag
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurement and only have the
    // measurement with a product tag
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(1, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());
  }

  @Test
  void testOpenShiftEventMapsToUsageEvent() {
    // Given: I have an OpenShift event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(OPEN_SHIFT_SERVICE_TYPE);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement instanceHoursMeasurement = new Measurement();
    instanceHoursMeasurement.setMetricId(INSTANCE_HOURS);
    instanceHoursMeasurement.setValue(4.0);
    instanceHoursMeasurement.setProductTag(OPENSHIFT_DEDICATED_METRICS);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(OPENSHIFT_DEDICATED_METRICS);

    event.setMeasurements(List.of(instanceHoursMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurement and only have the
    // measurement with a product tag
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());

    assertEquals(2, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement instanceHoursResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> INSTANCE_HOURS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, instanceHoursResult.getValue());
    assertEquals(OPENSHIFT_DEDICATED_METRICS, instanceHoursResult.getProductTag());

    org.candlepin.subscriptions.json.Measurement coresResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> CORES.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(2.0, coresResult.getValue());
    assertEquals(OPENSHIFT_DEDICATED_METRICS, coresResult.getProductTag());
  }

  @Test
  void testAllFieldsMappedCorrectly() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:30:45Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(RHEL_FOR_X86);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(2, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());

    org.candlepin.subscriptions.json.Measurement coresResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> CORES.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(2.0, coresResult.getValue());
    assertEquals(RHEL_FOR_X86, coresResult.getProductTag());

    // Verify the timestamp components
    assertEquals(2026, usageEvent.getTimestamp().getYear());
    assertEquals(12, usageEvent.getTimestamp().getMonthValue());
    assertEquals(25, usageEvent.getTimestamp().getDayOfMonth());
    assertEquals(12, usageEvent.getTimestamp().getHour());
    assertEquals(30, usageEvent.getTimestamp().getMinute());
    assertEquals(45, usageEvent.getTimestamp().getSecond());
  }

  @Test
  void testDifferentProductTagsInMeasurements() {
    // Given: I have an event with a product tag inside the measurements
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    Measurement socketsMeasurement = new Measurement();
    socketsMeasurement.setMetricId(SOCKETS);
    socketsMeasurement.setValue(4.0);
    socketsMeasurement.setProductTag(RHEL_FOR_X86);

    Measurement coresMeasurement = new Measurement();
    coresMeasurement.setMetricId(CORES);
    coresMeasurement.setValue(2.0);
    coresMeasurement.setProductTag(RHEL_WORKSTATION);

    event.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    EventRecord eventRecord = new EventRecord(event);

    // When I map the event to a usage event
    UsageEvent usageEvent = mapper.mapToUsageEvent(eventRecord).orElse(null);

    // Then the usage event should have the product tag inside the measurements
    assertNotNull(usageEvent);
    assertEquals("test-instance-id", usageEvent.getTargetHost().getInstanceId());
    assertEquals("test-display-name", usageEvent.getTargetHost().getDisplayName());

    assertEquals(RHEL_FOR_X86, usageEvent.getMeasurements().getFirst().getProductTag());
    assertEquals(TEST_ORG_ID, usageEvent.getOrgId());
    assertEquals(2, usageEvent.getMeasurements().size());

    org.candlepin.subscriptions.json.Measurement socketsResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> SOCKETS.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(4.0, socketsResult.getValue());
    assertEquals(RHEL_FOR_X86, socketsResult.getProductTag());

    org.candlepin.subscriptions.json.Measurement coresResult =
        usageEvent.getMeasurements().stream()
            .filter(m -> CORES.equals(m.getMetricId()))
            .findFirst()
            .orElseThrow();
    assertEquals(2.0, coresResult.getValue());
    assertEquals(RHEL_WORKSTATION, coresResult.getProductTag());
  }
}
