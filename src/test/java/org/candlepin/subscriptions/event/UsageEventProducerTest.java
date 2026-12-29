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

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.Measurement;
import org.candlepin.subscriptions.json.TargetHost;
import org.candlepin.subscriptions.json.UsageEvent;
import org.candlepin.subscriptions.task.TaskQueueProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.retry.support.RetryTemplate;

@ExtendWith(MockitoExtension.class)
class UsageEventProducerTest {
  @Mock private KafkaTemplate<String, UsageEvent> kafkaTemplate;
  @Mock private EventToUsageEventMapper mapper;

  private UsageEventProducer producer;

  private static final String TEST_TOPIC = "platform.rhsm-subscriptions.usage";
  private static final String TEST_ORG_ID = "test-org-123";
  private static final String RHEL_SYSTEM = "RHEL System";
  private static final String RHEL_FOR_X86 = "RHEL for x86";
  private static final String SOCKETS = "Sockets";
  private static final String CORES = "Cores";

  @BeforeEach
  void setup() {
    TaskQueueProperties props = new TaskQueueProperties();
    props.setTopic(TEST_TOPIC);
    producer = new UsageEventProducer(kafkaTemplate, new RetryTemplate(), props, mapper);
  }

  @Test
  void testProduceUsageEventsSuccessfully() {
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

    EventRecord eventRecord = new EventRecord(event);

    // Create the expected UsageEvent
    UsageEvent expectedUsageEvent = new UsageEvent();
    expectedUsageEvent.setOrgId(TEST_ORG_ID);
    expectedUsageEvent.setServiceType(RHEL_SYSTEM);
    expectedUsageEvent.setTimestamp(event.getTimestamp());

    // Create the expected TargetHost
    TargetHost targetHost = new TargetHost();
    targetHost.setInstanceId(event.getInstanceId());
    targetHost.setDisplayName(event.getDisplayName().orElse(null));
    expectedUsageEvent.setTargetHost(targetHost);
    expectedUsageEvent.setMeasurements(List.of(socketsMeasurement, coresMeasurement));

    // Mock the mapper to return the expected UsageEvent
    when(mapper.mapToUsageEvent(eventRecord)).thenReturn(Optional.of(expectedUsageEvent));

    // When: I call the produceUsageEvents method
    producer.produceUsageEvents(List.of(eventRecord));
    // Then: the kafkaTemplate should have been called the topic 1 time using the org id as a key,
    // and it should match the expected usage event
    verify(kafkaTemplate, times(1)).send(TEST_TOPIC, TEST_ORG_ID, expectedUsageEvent);
  }

  @Test
  void testNullUsageEventIsNotSent() {
    // Given: I have an event without a measurement
    Event event = new Event();
    event.setOrgId(TEST_ORG_ID);
    event.setServiceType(RHEL_SYSTEM);
    event.setTimestamp(OffsetDateTime.parse("2026-12-25T12:00:00Z"));
    event.setEventId(UUID.randomUUID());
    event.setInstanceId("test-instance-id");
    event.setDisplayName(Optional.of("test-display-name"));

    EventRecord eventRecord = new EventRecord(event);

    // Mock the mapper to return the expected UsageEvent
    when(mapper.mapToUsageEvent(eventRecord)).thenReturn(Optional.empty());

    // When: I call the produceUsageEvents method with the event record that does not have a
    // measurement and produces a null usage event
    producer.produceUsageEvents(List.of(eventRecord));

    // Then: no method of the kafkaTemplate should be called
    verifyNoInteractions(kafkaTemplate);
  }

  @Test
  void testHandlesEmptyEventRecordList() {
    // Given: I have an empty event record list and When I call the produceUsageEvents method
    producer.produceUsageEvents(Collections.emptyList());

    // Then: no method of the kafkaTemplate should be called
    verifyNoInteractions(kafkaTemplate);
  }

  @Test
  void testMixedListSendsOnlyMappedEvents() {
    // Given: a list with 3 records — 2 that map successfully and 1 that doesn't (e.g. HBI event)
    // EventRecord.equals() compares fields, so give each record a distinct instanceId
    Event paygEvent1 = new Event();
    paygEvent1.setInstanceId("payg-instance-1");
    EventRecord mapped1 = new EventRecord(paygEvent1);

    Event hbi = new Event();
    hbi.setInstanceId("hbi-instance");
    EventRecord unmapped = new EventRecord(hbi);

    Event paygEvent2 = new Event();
    paygEvent2.setInstanceId("payg-instance-2");
    EventRecord mapped2 = new EventRecord(paygEvent2);

    UsageEvent expectedUsageEvent = new UsageEvent();
    expectedUsageEvent.setOrgId(TEST_ORG_ID);
    when(mapper.mapToUsageEvent(mapped1)).thenReturn(Optional.of(expectedUsageEvent));
    when(mapper.mapToUsageEvent(unmapped)).thenReturn(Optional.empty());
    when(mapper.mapToUsageEvent(mapped2)).thenReturn(Optional.of(expectedUsageEvent));

    // When: I call produceUsageEvents with the mixed list
    producer.produceUsageEvents(List.of(mapped1, unmapped, mapped2));

    // Then: kafkaTemplate.send is called only for the 2 events that mapped successfully
    verify(kafkaTemplate, times(2)).send(TEST_TOPIC, TEST_ORG_ID, expectedUsageEvent);
  }
}
