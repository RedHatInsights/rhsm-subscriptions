# Usage Event Consumer

**Functional Area:** Kafka usage event consumption and message processing

This test plan covers the consumption and processing of usage events from Kafka topics:
- Messages IN from Kafka usage topics → Parse/Validate → Process Events → Log verification
- Events IN from SERVICE_INSTANCE_INGRESS → Flatten → Save to DB → Produce UsageEvent to USAGE topic

**Related Components:**
- Kafka message consumption
- UsageEvent deserialization
- Event logging and verification
- Batch message processing
- Event-driven tally (ENABLE_EVENT_DRIVEN_TALLY feature flag)
- Event validation and error handling

---

# Test Cases

## Usage Event Consumption

**usage-consumer-TC001 - Single usage event consumption from Kafka**

Test Method: `UsageEventConsumerComponentTest::shouldConsumeUsageEventFromKafka()`

- **Description**: Verify that a single usage event can be successfully consumed from Kafka and processed by the service
- **Setup**:
    - swatch-tally service is running
    - Kafka bridge subscribed to USAGE topic
    - Test organization (test-org-123) is ready to receive events
- **Action**:
    - Create a UsageEvent with:
        - orgId: "test-org-123"
        - serviceType: "RHEL System"
        - instanceId: "instance-001"
        - timestamp: current time
        - measurement: Cores = 4.0
    - Publish UsageEvent to USAGE Kafka topic via kafkaBridge
- **Verification**:
    - Service logs contain "Received" and "usage event(s) from kafka"
    - Service logs contain "Processing usage event for org_id: test-org-123"
    - Event is properly deserialized and processed
- **Expected Result**:
    - Service successfully consumes single usage event from Kafka
    - Event is logged with correct organization ID
    - No errors or exceptions during processing

**usage-consumer-TC002 - Multiple usage events consumption from Kafka**

Test Method: `UsageEventConsumerComponentTest::shouldConsumeMultipleUsageEvents()`

- **Description**: Verify that multiple usage events for the same organization can be consumed in sequence and each is processed correctly
- **Setup**:
    - swatch-tally service is running
    - Kafka bridge subscribed to USAGE topic
    - Test organization (test-org-456) is ready to receive events
    - Multiple events with different instance IDs and timestamps prepared
- **Action**:
    - Create 3 UsageEvents with:
        - Same orgId ("test-org-456") but different serviceTypes and instanceIds
        - Progressive timestamps (offset by hours: now, now+1h, now+2h)
        - serviceType: "OpenShift Cluster"
        - instanceIds: "cluster-0", "cluster-1", "cluster-2"
        - measurements: Cores = 8.0, 9.0, 10.0 respectively
    - Publish all 3 UsageEvents to USAGE Kafka topic via kafkaBridge in sequence
- **Verification**:
    - Service logs contain "Received" and "usage event(s) from kafka" indicating batch processing
    - Service logs contain "Processing usage event for org_id: test-org-456" for each event
    - All 3 events are individually processed and logged
    - Event sequence is maintained with correct measurement values
- **Expected Result**:
    - Service successfully consumes and processes multiple usage events
    - Batch processing works correctly for variable-sized message sets
    - Each event is individually logged with its associated data
    - Service handles variable measurement values and timestamps appropriately

## Event-Driven Tally Flow

**usage-consumer-TC003 - When the 'ENABLE_EVENT_DRIVEN_TALLY' flag is enabled, events are flattened, saved to the DB, and a usage event is sent to kafka**

Test Method: `UsageEventConsumerComponentTest::shouldFlattenAndSaveEventToDbThenSendAUsageEvent()`

- **Description**: Verify that when an event is received and the ENABLE_EVENT_DRIVEN_TALLY flag is enabled, the event is flattened, saved to the DB, and a usage event is sent to kafka
- **Setup**:
    - swatch-tally service is running
    - ENABLE_EVENT_DRIVEN_TALLY feature flag is ENABLED via unleash
    - Kafka bridge subscribed to SERVICE_INSTANCE_INGRESS topic (input) and USAGE topic (output)
    - Kafka bridge uses binary format for USAGE topic consumption
    - Test organization (test-org-789) is ready to receive events
- **Action**:
    - Create an Event with:
        - orgId: "test-org-789"
        - instanceId: "instance-001"
        - timestamp: current time
        - measurement: vCPUs = 4.0
        - product: RHEL_FOR_X86_ELS_PAYG
    - Publish Event to SERVICE_INSTANCE_INGRESS Kafka topic via kafkaBridge
- **Verification**:
    - Service logs contain "Event-driven tally: Saved 1"
    - Service logs contain "Produced 1 UsageEvent messages"
    - Service logs contain "Processing usage event for org_id: test-org-789"
    - UsageEvent is consumed from USAGE Kafka topic via waitForKafkaMessage
    - UsageEvent has correct orgId, serviceType ("RHEL System"), and metricId
    - UsageEvent measurement has correct productTag
- **Expected Result**:
    - Event is flattened and saved to the DB
    - UsageEvent is sent to the USAGE Kafka topic with correct mapping
    - End-to-end flow verified via Kafka message consumption

**usage-consumer-TC004 - When the 'ENABLE_EVENT_DRIVEN_TALLY' flag is disabled, traditional flow is used**

Test Method: `UsageEventConsumerComponentTest::shouldUseTraditionalFlowWhenFlagDisabled()`

- **Description**: Verify that when the ENABLE_EVENT_DRIVEN_TALLY flag is disabled, the system uses the traditional flow (conflict resolution, DB persistence, NO UsageEvent production)
- **Setup**:
    - swatch-tally service is running
    - ENABLE_EVENT_DRIVEN_TALLY feature flag is DISABLED via unleash
    - Kafka bridge subscribed to SERVICE_INSTANCE_INGRESS topic
    - Test organization (test-org-traditional) is ready to receive events
- **Action**:
    - Disable the ENABLE_EVENT_DRIVEN_TALLY flag via `unleash.disableEventDrivenTally()`
    - Create an Event with:
        - orgId: "test-org-traditional"
        - instanceId: "instance-002"
        - timestamp: current time
        - measurement: vCPUs = 8.0
        - product: RHEL_FOR_X86_ELS_PAYG
    - Publish Event to SERVICE_INSTANCE_INGRESS Kafka topic
- **Verification**:
    - Service logs contain "Feature flag DISABLED - using traditional flow (conflict resolution & DB persistence, NO UsageEvents)"
- **Expected Result**:
    - Traditional flow is used with conflict resolution
    - Event is saved to DB but NO UsageEvent is produced
    - Feature flag correctly controls the flow behavior

**usage-consumer-TC005 - Multiple events are all processed individually when flag is enabled**

Test Method: `UsageEventConsumerComponentTest::shouldProcessAllValidEventsInBatch()`

- **Description**: Verify that when multiple valid events are sent in sequence with the flag enabled, all events are flattened, saved to DB, and UsageEvents are produced for each. Each event is processed as an individual Kafka message.
- **Setup**:
    - swatch-tally service is running
    - ENABLE_EVENT_DRIVEN_TALLY feature flag is ENABLED via unleash
    - Kafka bridge subscribed to SERVICE_INSTANCE_INGRESS and USAGE topics
    - Test organization (test-org-batch) is ready to receive events
- **Action**:
    - Enable the ENABLE_EVENT_DRIVEN_TALLY flag via `unleash.enableEventDrivenTally()`
    - Create 3 valid Events with:
        - Same orgId ("test-org-batch")
        - Different instanceIds: "instance-0", "instance-1", "instance-2"
        - Progressive timestamps (now, now+1h, now+2h)
        - Different measurements: 10.0, 11.0, 12.0 vCPUs
        - Valid product: RHEL_FOR_X86_ELS_PAYG
    - Publish all 3 Events to SERVICE_INSTANCE_INGRESS topic in sequence
- **Verification**:
    - Service logs contain "Event-driven tally: Saved 1" at least 3 times (each event processed individually)
    - Service logs contain "Produced 1 UsageEvent messages" at least 3 times
- **Expected Result**:
    - All 3 events are flattened and saved to DB
    - All 3 UsageEvents are produced to Kafka
    - Each event is processed as a separate Kafka message

**usage-consumer-TC008 - Events with measurement-level product tags (QPC/HBI normalized) are processed correctly**

Test Method: `UsageEventConsumerComponentTest::shouldProcessEventsWithProductInFacts()`

- **Description**: Verify that events where the product tag is on the measurement (not at the event level) are correctly processed through the event-driven tally flow. This emulates the normalized output from swatch-metrics-hbi for QPC-sourced hosts, where product is derived from HBI facts rather than explicit event-level product tags.
- **Setup**:
    - swatch-tally service is running
    - ENABLE_EVENT_DRIVEN_TALLY feature flag is ENABLED via unleash
    - Kafka bridge subscribed to SERVICE_INSTANCE_INGRESS topic (input) and USAGE topic (output)
    - Kafka bridge uses binary format for USAGE topic consumption
    - Test organization (test-org-252) is ready to receive events
- **Action**:
    - Enable the ENABLE_EVENT_DRIVEN_TALLY flag via `unleash.enableEventDrivenTally()`
    - Create an Event matching HBI-normalized QPC output:
        - eventSource: "HBI_EVENT"
        - eventType: "INSTANCE_CREATED"
        - orgId: "test-org-252"
        - instanceId: "instance-003"
        - serviceType: "HBI_HOST"
        - timestamp: current time
        - No event-level product_tag (absent)
        - No product IDs (empty list)
        - No role
        - measurement: Sockets = 2.0, with product_tag "RHEL for x86" on the measurement
    - Publish Event to SERVICE_INSTANCE_INGRESS Kafka topic via kafkaBridge
- **Verification**:
    - Service logs contain "Event-driven tally: Saved 1"
    - Service logs contain "Produced 1 UsageEvent messages"
    - UsageEvent is consumed from USAGE Kafka topic via waitForKafkaMessage
    - UsageEvent has correct orgId and metricId ("Sockets")
    - UsageEvent measurement has correct productTag ("RHEL for x86")
- **Expected Result**:
    - Event with measurement-level product tags is accepted by validation (not rejected by autoPopulateProductTags fallback)
    - Event is flattened and saved to the DB
    - UsageEvent is sent to the USAGE Kafka topic with correct product tag mapping
    - Measurement-level product tag is preserved through the pipeline

## Validation and Error Handling

**usage-consumer-TC006 - Events with validation errors are rejected**

Test Method: `UsageEventConsumerComponentTest::shouldRejectEventsWithValidationErrors()`

- **Description**: Verify that events with validation errors (null instanceId, negative measurements) are rejected and appropriate error logs are generated
- **Setup**:
    - swatch-tally service is running
    - ENABLE_EVENT_DRIVEN_TALLY feature flag is ENABLED via unleash
    - Kafka bridge subscribed to SERVICE_INSTANCE_INGRESS topic
    - Test organization (test-org-invalid) is ready to receive events
- **Action**:
    - Enable the ENABLE_EVENT_DRIVEN_TALLY flag
    - Test Case 1: Send Event with null instanceId
    - Test Case 2: Send Event with negative measurement value (-5.0)
- **Verification**:
    - For null instanceId:
        - Logs contain "Event.instanceId must not be null"
        - Logs contain "SUBSCRIPTIONS3005" and "invalid service instance event"
    - For negative measurement:
        - Logs contain "Event measurement value(s) must be >= 0"
    - Invalid events are not saved to DB
    - No UsageEvents are produced for invalid events
- **Expected Result**:
    - All validation errors are caught and logged appropriately
    - Invalid events are rejected without crashing the service
    - Each validation type is properly enforced

**usage-consumer-TC007 - Only valid events are processed when mixed with invalid events**

Test Method: `UsageEventConsumerComponentTest::shouldProcessOnlyValidEventsWhenMixedWithInvalid()`

- **Description**: Verify that when valid and invalid events are sent in sequence, only the valid events are processed while invalid ones are rejected without affecting valid event processing
- **Setup**:
    - swatch-tally service is running
    - ENABLE_EVENT_DRIVEN_TALLY feature flag is ENABLED via unleash
    - Kafka bridge subscribed to SERVICE_INSTANCE_INGRESS and USAGE topics
    - Test organization (test-org-mixed) is ready to receive events
- **Action**:
    - Enable the ENABLE_EVENT_DRIVEN_TALLY flag
    - Send valid Event #1 (instance-valid-1, 10.0 vCPUs)
    - Send invalid Event (null instanceId, 15.0 vCPUs)
    - Send valid Event #2 (instance-valid-2, 20.0 vCPUs)
- **Verification**:
    - Service logs contain "Event-driven tally: Saved 1" at least 2 times (only the 2 valid events)
    - Service logs contain "Produced 1 UsageEvent messages" at least 2 times (only for valid events)
    - Service logs contain "Event.instanceId must not be null" (for the invalid event)
    - Service logs contain "SUBSCRIPTIONS3005" and "invalid service instance event"
- **Expected Result**:
    - Only valid events are flattened, saved to DB, and produce UsageEvents
    - Invalid events are rejected with appropriate error logging
    - Invalid events do not prevent valid events from being processed
    - System demonstrates resilience to partial failures
