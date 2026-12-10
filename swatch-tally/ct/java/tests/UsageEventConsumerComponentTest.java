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
package tests;

import static com.redhat.swatch.component.tests.utils.Topics.SWATCH_SERVICE_INSTANCE_INGRESS;
import static com.redhat.swatch.component.tests.utils.Topics.USAGE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static utils.TallyTestProducts.RHEL_FOR_X86_ELS_PAYG;
import static utils.TallyTestProducts.RHEL_FOR_X86;

import com.redhat.swatch.component.tests.api.ComponentTest;
import com.redhat.swatch.component.tests.api.DefaultMessageValidator;
import com.redhat.swatch.component.tests.api.KafkaBridge;
import com.redhat.swatch.component.tests.api.KafkaBridgeService;
import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.UsageEventBuilder;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.Measurement;
import org.candlepin.subscriptions.json.UsageEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

@Slf4j
@ComponentTest(name = "swatch-tally")
class UsageEventConsumerComponentTest extends BaseTallyComponentTest {

  @KafkaBridge
  static KafkaBridgeService kafkaBridgeWithUsage =
      new KafkaBridgeService().withFormat("binary").subscribeToTopic(USAGE);

  @AfterEach
  void tearDown() {
    unleash.disableEventDrivenTally();
  }

  @Test
  @TestPlanName("usage-consumer-TC001")
  void shouldConsumeUsageEventFromKafka() throws Exception {
    String orgId = "test-org-123";
    UsageEvent event =
        UsageEventBuilder.createUsageEvent()
            .withOrgId(orgId)
            .withServiceType("RHEL System")
            .withInstanceId("instance-001")
            .withTimestamp(OffsetDateTime.now())
            .withMeasurement("Cores", 4.0)
            .build();

    log.info("Publishing UsageEvent to kafka: {}", event);
    kafkaBridgeWithUsage.produceKafkaMessage(USAGE, event);
    log.info("Successfully sent UsageEvent message to topic: {}", USAGE);

    // Verify the message was consumed by checking logs
    logsVerifier.assertContains("Received", "usage event(s) from kafka");
    logsVerifier.assertContains("Processing usage event for org_id: " + orgId);
  }

  @Test
  @TestPlanName("usage-consumer-TC002")
  void shouldConsumeMultipleUsageEvents() throws Exception {
    String orgId = "test-org-456";
    OffsetDateTime now = OffsetDateTime.now();

    for (int i = 0; i < 3; i++) {
      UsageEvent event =
          UsageEventBuilder.createUsageEvent()
              .withOrgId(orgId)
              .withServiceType("OpenShift Cluster")
              .withInstanceId("cluster-" + i)
              .withTimestamp(now.plusHours(i))
              .withMeasurement("Cores", 8.0 + i)
              .build();

      kafkaBridgeWithUsage.produceKafkaMessage(USAGE, event);
      log.info("Published UsageEvent {} for org_id: {}", i, event.getOrgId());
    }

    log.info("Successfully sent 3 UsageEvent messages to topic: {}", USAGE);

    // Verify at least one batch of messages was consumed
    logsVerifier.assertContains("Received", "usage event(s) from kafka");
    logsVerifier.assertContains("Processing usage event for org_id: " + orgId);
  }

  @Test
  @TestPlanName("usage-consumer-TC003")
  void shouldFlattenAndSaveEventToDbThenSendAUsageEvent() {
    String orgId = "test-org-789";
    String instanceId = "instance-001";
    OffsetDateTime timestamp = OffsetDateTime.now();
    float measurement = 4.0F;
    String productTag = RHEL_FOR_X86_ELS_PAYG.productTag();
    String productId = RHEL_FOR_X86_ELS_PAYG.productId();
    String metricId = RHEL_FOR_X86_ELS_PAYG.metricIds().getFirst();

    unleash.enableEventDrivenTally();

    Event event =
        helpers.createPaygEventWithTimestamp(
            orgId,
            instanceId,
            timestamp.toString(),
            UUID.randomUUID().toString(),
            metricId,
            measurement,
            productId,
            productTag);
    event.setDisplayName(Optional.of("test-TC003"));

    kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, event);

    // Verify at least one batch of messages was consumed
    logsVerifier.assertContains("Event-driven tally: Saved 1");
    logsVerifier.assertContains("Produced 1 UsageEvent messages");
    logsVerifier.assertContains("Processing usage event for org_id: " + orgId);

    UsageEvent usageEvent =
        kafkaBridgeWithUsage.waitForKafkaMessage(
            USAGE,
            new DefaultMessageValidator<>(
                msg ->
                    orgId.equals(msg.getOrgId())
                        && "RHEL System".equals(msg.getServiceType())
                        && msg.getMeasurements().stream()
                            .anyMatch(m -> metricId.equals(m.getMetricId())),
                UsageEvent.class));

    assertNotNull(usageEvent);
    assertEquals(productTag, usageEvent.getMeasurements().getFirst().getProductTag());
  }

  @Test
  @TestPlanName("usage-consumer-TC004")
  void shouldUseTraditionalFlowWhenFlagDisabled() {
    String orgId = "test-org-traditional";
    String instanceId = "instance-002";
    OffsetDateTime timestamp = OffsetDateTime.now();
    float measurement = 8.0F;
    String productTag = RHEL_FOR_X86_ELS_PAYG.productTag();
    String productId = RHEL_FOR_X86_ELS_PAYG.productId();
    String metricId = RHEL_FOR_X86_ELS_PAYG.metricIds().getFirst();

    unleash.disableEventDrivenTally();

    Event event =
        helpers.createPaygEventWithTimestamp(
            orgId,
            instanceId,
            timestamp.toString(),
            UUID.randomUUID().toString(),
            metricId,
            measurement,
            productId,
            productTag);
    event.setDisplayName(Optional.of("test-TC004"));

    kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, event);

    // Verify traditional flow was used (conflict resolution, no UsageEvents produced)
    logsVerifier.assertContains(
        "Feature flag DISABLED - using traditional flow (conflict resolution & DB persistence, NO UsageEvents)");
  }

  @Test
  @TestPlanName("usage-consumer-TC005")
  void shouldProcessAllValidEventsInBatch() throws Exception {
    String orgId = "test-org-batch";
    OffsetDateTime timestamp = OffsetDateTime.now();
    String productTag = RHEL_FOR_X86_ELS_PAYG.productTag();
    String productId = RHEL_FOR_X86_ELS_PAYG.productId();
    String metricId = RHEL_FOR_X86_ELS_PAYG.metricIds().getFirst();

    unleash.enableEventDrivenTally();

    // Create 3 valid events
    for (int i = 0; i < 3; i++) {
      Event event =
          helpers.createPaygEventWithTimestamp(
              orgId,
              "instance-" + i,
              timestamp.plusHours(i).toString(),
              UUID.randomUUID().toString(),
              metricId,
              (float) (10.0 + i),
              productId,
              productTag);
      event.setDisplayName(Optional.of("test-TC005-" + i));

      kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, event);
    }

    // Verify all 3 events were saved and produced (each processed individually)
    logsVerifier.assertContainsAtLeast(3, "Event-driven tally: Saved 1");
    logsVerifier.assertContainsAtLeast(3, "Produced 1 UsageEvent messages");
  }

  @Test
  @TestPlanName("usage-consumer-TC006")
  void shouldRejectEventsWithValidationErrors() throws Exception {
    String orgId = "test-org-invalid";
    OffsetDateTime timestamp = OffsetDateTime.now();
    String productTag = RHEL_FOR_X86_ELS_PAYG.productTag();
    String productId = RHEL_FOR_X86_ELS_PAYG.productId();
    String metricId = RHEL_FOR_X86_ELS_PAYG.metricIds().getFirst();

    unleash.enableEventDrivenTally();

    // Test Case 1: Event with null instanceId
    Event eventWithNullInstanceId =
        helpers.createPaygEventWithTimestamp(
            orgId,
            null, // null instanceId
            timestamp.toString(),
            UUID.randomUUID().toString(),
            metricId,
            10.0F,
            productId,
            productTag);
    kafkaBridgeWithUsage.produceKafkaMessage(
        SWATCH_SERVICE_INSTANCE_INGRESS, eventWithNullInstanceId);

    logsVerifier.assertContains("Event.instanceId must not be null");
    logsVerifier.assertContains("SUBSCRIPTIONS3005", "invalid service instance event");

    // Test Case 2: Event with negative measurement value
    Event eventWithNegativeMeasurement =
        helpers.createPaygEventWithTimestamp(
            orgId,
            "instance-negative",
            timestamp.toString(),
            UUID.randomUUID().toString(),
            metricId,
            -5.0F, // negative value
            productId,
            productTag);
    kafkaBridgeWithUsage.produceKafkaMessage(
        SWATCH_SERVICE_INSTANCE_INGRESS, eventWithNegativeMeasurement);

    logsVerifier.assertContains("Event measurement value(s) must be >= 0");
  }

  @Test
  @TestPlanName("usage-consumer-TC007")
  void shouldProcessOnlyValidEventsWhenMixedWithInvalid() throws Exception {
    String orgId = "test-org-mixed";
    OffsetDateTime timestamp = OffsetDateTime.now();
    String productTag = RHEL_FOR_X86_ELS_PAYG.productTag();
    String productId = RHEL_FOR_X86_ELS_PAYG.productId();
    String metricId = RHEL_FOR_X86_ELS_PAYG.metricIds().getFirst();

    unleash.enableEventDrivenTally();

    // Send 2 valid events
    Event validEvent1 =
        helpers.createPaygEventWithTimestamp(
            orgId,
            "instance-valid-1",
            timestamp.toString(),
            UUID.randomUUID().toString(),
            metricId,
            10.0F,
            productId,
            productTag);
    validEvent1.setDisplayName(Optional.of("valid-event-1"));
    kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, validEvent1);

    // Send 1 invalid event (null instanceId)
    Event invalidEvent =
        helpers.createPaygEventWithTimestamp(
            orgId,
            null, // null instanceId - invalid
            timestamp.plusHours(1).toString(),
            UUID.randomUUID().toString(),
            metricId,
            15.0F,
            productId,
            productTag);
    kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, invalidEvent);

    // Send another valid event
    Event validEvent2 =
        helpers.createPaygEventWithTimestamp(
            orgId,
            "instance-valid-2",
            timestamp.plusHours(2).toString(),
            UUID.randomUUID().toString(),
            metricId,
            20.0F,
            productId,
            productTag);
    validEvent2.setDisplayName(Optional.of("valid-event-2"));
    kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, validEvent2);

    // Verify valid events were saved and UsageEvents produced (each processed individually)
    logsVerifier.assertContainsAtLeast(2, "Event-driven tally: Saved 1");
    logsVerifier.assertContainsAtLeast(2, "Produced 1 UsageEvent messages");

    // Verify the invalid event was rejected
    logsVerifier.assertContains("Event.instanceId must not be null");
    logsVerifier.assertContains("SUBSCRIPTIONS3005", "invalid service instance event");
  }

  @Test
  @TestPlanName("usage-consumer-TC008")
  void shouldProcessEventsWithProductInFacts() throws Exception {
    String orgId = "test-org-252";
    String instanceId = "instance-003";
    OffsetDateTime timestamp = OffsetDateTime.now();

    unleash.enableEventDrivenTally();

    // Creating the event
    Event event = new Event();
    event.setEventSource("HBI_EVENT");
    event.setEventType("INSTANCE_CREATED");
    event.setOrgId(orgId);
    event.setInstanceId(instanceId);
    event.setEventId(UUID.randomUUID());
    event.setServiceType("HBI_HOST");
    event.setTimestamp(timestamp);
    event.setRecordDate(timestamp);
    event.setExpiration(Optional.of(timestamp.plusHours(1)));

    event.setProductIds(List.of());
    event.setConversion(false);

    event.setIsHypervisor(false);
    event.setIsVirtual(false);
    event.setIsUnmappedGuest(false);

    var measurement = new Measurement();
    measurement.setValue(2.0);
    measurement.setMetricId("Sockets");
    measurement.setProductTag("RHEL for x86");
    event.setMeasurements(List.of(measurement));

    kafkaBridgeWithUsage.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, event);

    logsVerifier.assertContains("Event-driven tally: Saved 1");
    logsVerifier.assertContains("Produced 1 UsageEvent messages");

    UsageEvent usageEvent =
            kafkaBridgeWithUsage.waitForKafkaMessage(
                    USAGE,
                    new DefaultMessageValidator<>(
                            msg ->
                                    orgId.equals(msg.getOrgId())
                                            && msg.getMeasurements().stream()
                                            .anyMatch(m -> "Sockets".equals(m.getMetricId())),
                            UsageEvent.class));

    assertNotNull(usageEvent);
    assertEquals("RHEL for x86", usageEvent.getMeasurements().getFirst().getProductTag());
  }
}
