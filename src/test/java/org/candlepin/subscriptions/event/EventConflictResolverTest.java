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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.candlepin.clock.ApplicationClock;
import org.candlepin.subscriptions.db.EventRecordRepository;
import org.candlepin.subscriptions.db.model.EventKey;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.Event.AmendmentType;
import org.candlepin.subscriptions.json.Event.BillingProvider;
import org.candlepin.subscriptions.json.Event.HardwareType;
import org.candlepin.subscriptions.json.Event.Sla;
import org.candlepin.subscriptions.json.Event.Usage;
import org.candlepin.subscriptions.json.Measurement;
import org.candlepin.subscriptions.test.TestClockConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EventConflictResolverTest {

  private static final ApplicationClock CLOCK = new TestClockConfiguration().adjustableClock();
  private static final ObjectMapper MAPPER;
  public static final String ROSA = "rosa";
  public static final String OSD = "OpenShift-dedicated-metrics";
  public static final String RHODS = "rhods";
  public static final String CORES = "cores";
  public static final String INSTANCE_HOURS = "instance-hours";

  static {
    MAPPER = new ObjectMapper();
    MAPPER.registerModule(new Jdk8Module());
    MAPPER.registerModule(new JavaTimeModule());
    MAPPER.enable(SerializationFeature.INDENT_OUTPUT);
  }

  @Mock private EventRecordRepository repo;
  private EventConflictResolver resolver;

  @BeforeEach
  void setupTest() {
    ResolvedEventMapper mapper = Mappers.getMapper(ResolvedEventMapper.class);
    EventNormalizer normalizer = new EventNormalizer(mapper);
    PaygEventResolutionStrategy paygStrategy =
        new PaygEventResolutionStrategy(repo, mapper, normalizer);
    this.resolver = new EventConflictResolver(repo, mapper, List.of(paygStrategy));
  }

  static Stream<Arguments> noResolutionRequiredScenarios() {
    return Stream.of(
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of()),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 6.0))),
            List.of()),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 6.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0)),
                event(Set.of(OSD), Map.of(CORES, 6.0)),
                event(Set.of(RHODS), Map.of(CORES, 6.0))),
            List.of()),
        Arguments.of(
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0)),
                event(Set.of(OSD), Map.of(CORES, 6.0)),
                event(Set.of(RHODS), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 6.0))),
            List.of()),
        Arguments.of(
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 10.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 10.0))),
            List.of()),
        Arguments.of(
            List.of(
                event(Set.of(ROSA, OSD), Map.of(CORES, 6.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 10.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0)),
                event(Set.of(OSD), Map.of(CORES, 6.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 10.0))),
            List.of()));
  }

  @ParameterizedTest
  @MethodSource("noResolutionRequiredScenarios")
  void testNoResolutionRequiredScenarios(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    testResolutionScenario(expectedExisting, expectedIncoming, expectedResolved);
  }

  static Stream<Arguments> resolutionRequiredScenarios() {
    return Stream.of(
        // Different value triggers amendments
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 8.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 8.0)))),
        // Different hardware type triggers amendments.
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0)).withHardwareType(HardwareType.CLOUD)),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 6.0)).withHardwareType(HardwareType.CLOUD))),
        // Different SLA triggers amendments.
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0)).withSla(Sla.SELF_SUPPORT)),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 6.0)).withSla(Sla.SELF_SUPPORT))),
        // Different Usage triggers amendments.
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0)).withUsage(Usage.PRODUCTION)),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 6.0)).withUsage(Usage.PRODUCTION))),
        // Different Billing provider triggers amendments.
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0)).withBillingProvider(BillingProvider.GCP)),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 6.0)).withBillingProvider(BillingProvider.GCP))),
        // Different billing account ID triggers amendment
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 6.0))
                    .withBillingProvider(BillingProvider.GCP)
                    .withBillingAccountId("test-ba-1")),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 6.0))
                    .withBillingProvider(BillingProvider.GCP)
                    .withBillingAccountId("test-ba-1"))));
  }

  @ParameterizedTest
  @MethodSource("resolutionRequiredScenarios")
  void testResolutionRequiredScenarios(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    testResolutionScenario(expectedExisting, expectedIncoming, expectedResolved);
  }

  static Stream<Arguments> basicAmendmentsScenarios() {
    return Stream.of(
        // No event conflicts yields new result.
        Arguments.of(
            List.of(), List.of(event(Map.of(CORES, 12.0))), List.of(event(Map.of(CORES, 12.0)))),
        // Events with different timestamps do not conflict.
        Arguments.of(
            List.of(),
            List.of(
                event(Map.of(CORES, 1.0)).withTimestamp(CLOCK.now()),
                event(Map.of(CORES, 3.0)).withTimestamp(CLOCK.now().plusHours(2))),
            List.of(
                event(Map.of(CORES, 1.0)).withTimestamp(CLOCK.now()),
                event(Map.of(CORES, 3.0)).withTimestamp(CLOCK.now().plusHours(2)))),
        // Event conflict with identical measurement is deducted. The deducted
        // event metadata should match the existing event, and the new event
        // metadata should match the incoming.
        Arguments.of(
            List.of(event(Map.of(CORES, 12.0))),
            List.of(event(Map.of(CORES, 12.0)).withHardwareType(HardwareType.CLOUD)),
            List.of(
                deduction(Map.of(CORES, -12.0)),
                event(Map.of(CORES, 12.0)).withHardwareType(HardwareType.CLOUD))),
        // Duplicate incoming events results in a single deduction
        Arguments.of(
            List.of(),
            List.of(
                event(Map.of(CORES, 1.0)).withHardwareType(HardwareType.CLOUD),
                event(Map.of(CORES, 1.0))),
            List.of(
                event(Map.of(CORES, 1.0)).withHardwareType(HardwareType.CLOUD),
                deduction(Map.of(CORES, -1.0)).withHardwareType(HardwareType.CLOUD),
                event(Map.of(CORES, 1.0)))),
        // Duplicate incoming events with incoming conflict is resolved.
        Arguments.of(
            List.of(),
            List.of(
                event(Map.of(CORES, 1.0)), event(Map.of(CORES, 1.0)), event(Map.of(CORES, 5.0))),
            List.of(
                event(Map.of(CORES, 1.0)),
                deduction(Map.of(CORES, -1.0)),
                event(Map.of(CORES, 5.0)))),
        // Conflict with different measurement value, yields amendment plus incoming value.
        Arguments.of(
            List.of(event(Map.of(CORES, 5.0))),
            List.of(event(Map.of(CORES, 15.0))),
            List.of(deduction(Map.of(CORES, -5.0)), event(Map.of(CORES, 15.0)))),
        // Event conflict with existing amendment resolves to additional amendment.
        Arguments.of(
            List.of(
                event(Map.of(CORES, 5.0)),
                deduction(Map.of(CORES, -5.0)),
                event(Map.of(CORES, 15.0))),
            List.of(event(Map.of(CORES, 20.0))),
            List.of(deduction(Map.of(CORES, -15.0)), event(Map.of(CORES, 20.0)))),
        // Conflict with different measurement value yields amendment plus incoming value
        // for single instance only. Net new event for other instance.
        Arguments.of(
            // Instance 1
            List.of(event(Map.of(CORES, 5.0))),
            List.of(
                // Instance 1
                event(Map.of(CORES, 15.0)),
                // Instance 2
                event(Map.of(CORES, 5.0)).withInstanceId("instance_2")),
            List.of(
                deduction(Map.of(CORES, -5.0)),
                event(Map.of(CORES, 15.0)),
                event(Map.of(CORES, 5.0)).withInstanceId("instance_2"))),
        // Conflict with different measurement value yields amendment plus incoming value
        // for both instance.
        Arguments.of(
            List.of(
                event(Map.of(CORES, 5.0)), event(Map.of(CORES, 5.0)).withInstanceId("instance_2")),
            List.of(
                event(Map.of(CORES, 15.0)),
                event(Map.of(CORES, 10.0)).withInstanceId("instance_2")),
            List.of(
                deduction(Map.of(CORES, -5.0)),
                event(Map.of(CORES, 15.0)),
                deduction(Map.of(CORES, -5.0)).withInstanceId("instance_2"),
                event(Map.of(CORES, 10.0)).withInstanceId("instance_2"))),
        // Events with conflicts with multiple timestamps are resolved.
        Arguments.of(
            List.of(
                event(Map.of(CORES, 1.0)),
                event(Map.of(CORES, 1.0)).withTimestamp(CLOCK.now().plusHours(2))),
            List.of(
                event(Map.of(CORES, 2.0)),
                event(Map.of(CORES, 4.0)).withTimestamp(CLOCK.now().plusHours(2))),
            List.of(
                deduction(Map.of(CORES, -1.0)),
                event(Map.of(CORES, 2.0)),
                deduction(Map.of(CORES, -1.0)).withTimestamp(CLOCK.now().plusHours(2)),
                event(Map.of(CORES, 4.0)).withTimestamp(CLOCK.now().plusHours(2)))));
  }

  @ParameterizedTest
  @MethodSource("basicAmendmentsScenarios")
  void testBasicAmendmentsScenario(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    testResolutionScenario(expectedExisting, expectedIncoming, expectedResolved);
  }

  static Stream<Arguments> basicMultipleMeasurementAmendmentsScenarios() {
    return Stream.of(
        // Multiple existing events with different measurements and single incoming measurement
        // change results in amendment for only one measurement.
        Arguments.of(
            List.of(event(Map.of(CORES, 10.0)), event(Map.of(INSTANCE_HOURS, 2.0))),
            List.of(event(Map.of(CORES, 12.0))),
            List.of(deduction(Map.of(CORES, -10.0)), event(Map.of(CORES, 12.0)))),
        // Single incoming event with multiple measurements amend each measurement.
        Arguments.of(
            List.of(event(Map.of(CORES, 10.0)), event(Map.of(INSTANCE_HOURS, 2.0))),
            List.of(event(Map.of(CORES, 12.0, INSTANCE_HOURS, 4.0))),
            List.of(
                deduction(Map.of(CORES, -10.0)),
                deduction(Map.of(INSTANCE_HOURS, -2.0)),
                event(Map.of(CORES, 12.0)),
                event(Map.of(INSTANCE_HOURS, 4.0)))),
        // Single measurement amendment when existing conflicting event has multiple measurements.
        Arguments.of(
            List.of(event(Map.of(CORES, 10.0, INSTANCE_HOURS, 2.0))),
            List.of(event(Map.of(CORES, 12.0))),
            List.of(deduction(Map.of(CORES, -10.0)), event(Map.of(CORES, 12.0)))),
        Arguments.of(
            List.of(event(Map.of(CORES, 10.0, INSTANCE_HOURS, 2.0))),
            List.of(event(Map.of(CORES, 12.0, INSTANCE_HOURS, 5.0))),
            List.of(
                deduction(Map.of(CORES, -10.0)),
                deduction(Map.of(INSTANCE_HOURS, -2.0)),
                event(Map.of(CORES, 12.0)),
                event(Map.of(INSTANCE_HOURS, 5.0)))),
        Arguments.of(
            List.of(event(Map.of(CORES, 10.0, INSTANCE_HOURS, 2.0))),
            List.of(event(Map.of(CORES, 12.0)), event(Map.of(CORES, 20.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Map.of(CORES, -10.0)),
                event(Map.of(CORES, 12.0)),
                deduction(Map.of(CORES, -12.0)),
                deduction(Map.of(INSTANCE_HOURS, -2.0)),
                event(Map.of(CORES, 20.0)),
                event(Map.of(INSTANCE_HOURS, 40.0)))),
        Arguments.of(
            List.of(event(Map.of(CORES, 4.0, INSTANCE_HOURS, 1.0))),
            List.of(
                event(Map.of(CORES, 4.0, INSTANCE_HOURS, 1.0)),
                event(Map.of(CORES, 8.0, INSTANCE_HOURS, 2.0))),
            List.of(
                deduction(Map.of(CORES, -4.0)),
                deduction(Map.of(INSTANCE_HOURS, -1.0)),
                event(Map.of(CORES, 8.0)),
                event(Map.of(INSTANCE_HOURS, 2.0)))));
  }

  @ParameterizedTest
  @MethodSource("basicMultipleMeasurementAmendmentsScenarios")
  void basicMultipleMeasurementAmendmentsScenario(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    testResolutionScenario(expectedExisting, expectedIncoming, expectedResolved);
  }

  static Stream<Arguments> tagResolutionScenarios() {
    return Stream.of(
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 10.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 4.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -10.0)),
                event(Set.of(ROSA), Map.of(CORES, 4.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 4.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -10.0)),
                deduction(Set.of(OSD), Map.of(CORES, -10.0)),
                event(Set.of(ROSA), Map.of(CORES, 4.0)),
                event(Set.of(OSD), Map.of(CORES, 4.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 6.0))),
            List.of(event(Set.of(OSD), Map.of(CORES, 6.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 16.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 16.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 6.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                deduction(Set.of(OSD), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 10.0)),
                event(Set.of(OSD), Map.of(CORES, 10.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(
                event(Set.of(ROSA, OSD), Map.of(CORES, 10.0)),
                event(Set.of(OSD), Map.of(CORES, 8.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 10.0)),
                event(Set.of(OSD), Map.of(CORES, 10.0)),
                deduction(Set.of(OSD), Map.of(CORES, -10.0)),
                event(Set.of(OSD), Map.of(CORES, 8.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 6.0))),
            List.of(
                event(Set.of(ROSA, OSD), Map.of(CORES, 10.0)),
                event(Set.of(RHODS), Map.of(CORES, 8.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -6.0)),
                event(Set.of(ROSA), Map.of(CORES, 10.0)),
                event(Set.of(OSD), Map.of(CORES, 10.0)),
                event(Set.of(RHODS), Map.of(CORES, 8.0)))));
  }

  @ParameterizedTest
  @MethodSource("tagResolutionScenarios")
  void testTagResolutionScenarios(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    testResolutionScenario(expectedExisting, expectedIncoming, expectedResolved);
  }

  static Stream<Arguments> multipleMetricTagScenarios() {
    return Stream.of(
        Arguments.of(
            List.of(),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 10.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 20.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 10.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 20.0)))),
        Arguments.of(
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 10.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 20.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 20.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -10.0)),
                deduction(Set.of(ROSA), Map.of(INSTANCE_HOURS, -20.0)),
                event(Set.of(ROSA), Map.of(CORES, 20.0)),
                event(Set.of(OSD), Map.of(CORES, 20.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 40.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 40.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 10.0, INSTANCE_HOURS, 4.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0, INSTANCE_HOURS, 4.0))),
            List.of(
                event(Set.of(OSD), Map.of(CORES, 10.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 4.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA), Map.of(CORES, 10.0, INSTANCE_HOURS, 20.0))),
            List.of(event(Set.of(ROSA), Map.of(CORES, 20.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -10.0)),
                deduction(Set.of(ROSA), Map.of(INSTANCE_HOURS, -20.0)),
                event(Set.of(ROSA), Map.of(CORES, 20.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 40.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0, INSTANCE_HOURS, 20.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 20.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -10.0)),
                deduction(Set.of(OSD), Map.of(CORES, -10.0)),
                deduction(Set.of(ROSA), Map.of(INSTANCE_HOURS, -20.0)),
                deduction(Set.of(OSD), Map.of(INSTANCE_HOURS, -20.0)),
                event(Set.of(ROSA), Map.of(CORES, 20.0)),
                event(Set.of(OSD), Map.of(CORES, 20.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 40.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 40.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0, INSTANCE_HOURS, 20.0))),
            List.of(
                event(Set.of(ROSA), Map.of(CORES, 20.0, INSTANCE_HOURS, 40.0)),
                event(Set.of(OSD), Map.of(CORES, 20.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(CORES, -10.0)),
                deduction(Set.of(ROSA), Map.of(INSTANCE_HOURS, -20.0)),
                deduction(Set.of(OSD), Map.of(CORES, -10.0)),
                deduction(Set.of(OSD), Map.of(INSTANCE_HOURS, -20.0)),
                event(Set.of(ROSA), Map.of(CORES, 20.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 40.0)),
                event(Set.of(OSD), Map.of(CORES, 20.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 40.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0, INSTANCE_HOURS, 20.0))),
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(INSTANCE_HOURS, -20.0)),
                deduction(Set.of(OSD), Map.of(INSTANCE_HOURS, -20.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 40.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 40.0)))),
        Arguments.of(
            List.of(event(Set.of(ROSA, OSD), Map.of(CORES, 10.0, INSTANCE_HOURS, 20.0))),
            List.of(event(Set.of(ROSA, OSD, RHODS), Map.of(CORES, 10.0, INSTANCE_HOURS, 40.0))),
            List.of(
                deduction(Set.of(ROSA), Map.of(INSTANCE_HOURS, -20.0)),
                deduction(Set.of(OSD), Map.of(INSTANCE_HOURS, -20.0)),
                event(Set.of(ROSA), Map.of(INSTANCE_HOURS, 40.0)),
                event(Set.of(OSD), Map.of(INSTANCE_HOURS, 40.0)),
                event(Set.of(RHODS), Map.of(CORES, 10.0)))));
  }

  @ParameterizedTest
  @MethodSource("multipleMetricTagScenarios")
  void testMultipleMetricTagScenarios(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    testResolutionScenario(expectedExisting, expectedIncoming, expectedResolved);
  }

  void testResolutionScenario(
      List<EventArgument> expectedExisting,
      List<EventArgument> expectedIncoming,
      List<EventArgument> expectedResolved) {
    Set<EventKey> conflictCheckKeys =
        expectedIncoming.stream()
            .map(ea -> EventKey.fromEvent(ea.toEvent()))
            .collect(Collectors.toSet());
    List<EventRecord> existingEventRecords =
        expectedExisting.stream().map(EventArgument::toRecord).toList();
    existingEventRecords.forEach(existing -> {});

    when(repo.findConflictingEvents(conflictCheckKeys)).thenReturn(existingEventRecords);

    List<Event> incomingEvents = expectedIncoming.stream().map(EventArgument::toEvent).toList();
    List<EventRecord> resolved = resolver.resolveIncomingEventsWithStrategies(incomingEvents);

    List<Event> expectedResolvedEvents =
        expectedResolved.stream().map(EventArgument::toExpectedResolvedEvent).toList();
    assertEvents(expectedResolvedEvents, resolved.stream().map(EventRecord::getEvent).toList());
  }

  /**
   * Test that demonstrates the null recordDate issue in event flattening (SWATCH-3545).
   *
   * <p>This test shows how the ResolvedEventMapper.copy() method ignores recordDate during event
   * flattening, causing the UsageConflictTracker to make incorrect "latest" event determinations,
   * which leads to wrong amendment events.
   *
   * <p>The bug occurs when: 1. Events are retrieved from database (with valid recordDate) out of
   * order 2. Events go through flattening via normalizer.flattenEventUsage() 3.
   * ResolvedEventMapper.copy() ignores recordDate, setting it to null 4. UsageConflictTracker can't
   * determine the true "latest" event 5. Wrong deduction amendments are created
   *
   * <p>This test will FAIL until the bug is fixed by removing the @Mapping(target = "recordDate",
   * ignore = true) from ResolvedEventMapper.copy().
   */
  @Test
  void testConflictingEventsOrderDoesNotCauseIncorrectAmendments() {
    OffsetDateTime baseTime = CLOCK.now();

    // Create events with explicit recordDates to simulate database-retrieved events
    EventRecord existingEvent1 = event(Map.of(CORES, 8.0)).withTimestamp(baseTime).toRecord();
    existingEvent1.setRecordDate(baseTime.minusSeconds(2));
    existingEvent1.getEvent().setRecordDate(baseTime.minusSeconds(2));

    EventRecord existingDeductionEvent =
        deduction(Map.of(CORES, -8.0)).withTimestamp(baseTime).toRecord();
    existingDeductionEvent.setRecordDate(baseTime.minusSeconds(1));
    existingDeductionEvent.getEvent().setRecordDate(baseTime.minusSeconds(1));

    EventRecord existingAmendmentEvent =
        event(Map.of(CORES, 10.0)).withTimestamp(baseTime).toRecord();
    existingAmendmentEvent.setRecordDate(existingDeductionEvent.getRecordDate().plusNanos(300));
    existingAmendmentEvent
        .getEvent()
        .setRecordDate(existingDeductionEvent.getRecordDate().plusNanos(300));

    // Mock the repository to return these events out of order (simulating database query)
    Set<EventKey> eventKeys = Set.of(EventKey.fromEvent(existingEvent1.getEvent()));
    when(repo.findConflictingEvents(eventKeys))
        .thenReturn(List.of(existingDeductionEvent, existingAmendmentEvent, existingEvent1));

    // Create incoming event that conflicts
    List<Event> incomingEvents =
        List.of(event(Map.of(CORES, 50.0)).withTimestamp(baseTime).toEvent());

    // Execute the conflict resolution
    List<EventRecord> resolvedEvents = resolver.resolveIncomingEventsWithStrategies(incomingEvents);

    // The bug manifests here: due to null recordDate after flattening,
    // the resolver might create a deduction for the wrong event

    // Expected behavior: Should deduct the newer event (cores=12)
    List<Event> expectedEvents =
        List.of(
            deduction(Map.of(CORES, -10.0)).withTimestamp(baseTime).toExpectedResolvedEvent(),
            event(Map.of(CORES, 50.0)).withTimestamp(baseTime).toExpectedResolvedEvent());

    // This assertion should fail due to the bug
    List<Event> actualEvents = resolvedEvents.stream().map(EventRecord::getEvent).toList();

    // This will fail if the bug causes wrong deduction
    assertEvents(expectedEvents, actualEvents);
  }

  private static Event createEvent(String instanceId, OffsetDateTime timestamp) {
    return new Event()
        .withOrgId("org1")
        .withEventType("test_event_type")
        .withEventSource("test_source")
        .withServiceType("test_service_type")
        .withInstanceId(instanceId)
        .withProductTag(Set.of("Tag1"))
        .withTimestamp(timestamp);
  }

  private static Event withIncomingEvent(
      String instanceId, OffsetDateTime timestamp, List<Measurement> measurements) {
    Event existingEvent = createEvent(instanceId, timestamp);
    existingEvent.setMeasurements(measurements);
    return existingEvent;
  }

  private void assertMetricIdValue(Event event, String metricId, Double value) {
    List<Measurement> matching =
        event.getMeasurements().stream().filter(m -> metricId.equals(m.getMetricId())).toList();
    assertFalse(matching.isEmpty(), "Did not find an measurement matching metric_id: " + metricId);
    Measurement measurement = matching.get(0);
    assertEquals(metricId, measurement.getMetricId());
    assertEquals(value, measurement.getValue());
  }

  private void assertDeductionEvent(
      Event deductionEvent, String instanceId, String metricId, Double value) {
    assertEquals(instanceId, deductionEvent.getInstanceId());
    assertEquals(AmendmentType.DEDUCTION, deductionEvent.getAmendmentType());
    assertMetricIdValue(deductionEvent, metricId, value);
  }

  private void assertEvents(List<Event> expected, List<Event> actual) {
    // Because we have no control over the generated Event.equals and Lists must be in the same
    // order,
    // we need to sort the internal collections of events in order to make equals work correctly
    // when comparing results.
    sortEventCollections(expected);
    sortEventCollections(actual);

    assertEquals(expected.size(), actual.size(), printExpectation(expected, actual));
    for (Event e : expected) {
      assertTrue(actual.contains(e), printDoesNotContain(e, actual));
    }
  }

  private String printDoesNotContain(Event expected, List<Event> allEvents) {
    try {
      String expectedOutput = MAPPER.writeValueAsString(expected);
      String actualOutput = MAPPER.writeValueAsString(allEvents);
      return String.format("Event: %s%swas not found in: %s", expectedOutput, "\n", actualOutput);
    } catch (JsonProcessingException e) {
      throw new RuntimeException(e);
    }
  }

  private String printExpectation(List<Event> expected, List<Event> actual) {
    try {
      String expectedOutput = MAPPER.writeValueAsString(expected);
      String actualOutput = MAPPER.writeValueAsString(actual);
      return String.format("Expected: %s%sbut was: %s", expectedOutput, "\n", actualOutput);
    } catch (JsonProcessingException e) {
      throw new RuntimeException(e);
    }
  }

  private void sortEventCollections(List<Event> events) {
    events.forEach(event ->
        event.setMeasurements(
            event.getMeasurements().stream()
                .sorted(Comparator.comparing(Measurement::getMetricId))
                .toList()));
  }

  public static class EventArgument {
    private AmendmentType amendmentType;
    private String instanceId = "instance_1";
    private OffsetDateTime timestamp = CLOCK.now();
    private final Set<String> tags;
    private final Map<String, Double> measurements;
    private OffsetDateTime recordDate;
    private HardwareType hardwareType;
    private Sla sla;
    private Usage usage;
    private BillingProvider billingProvider;
    private String billingAccountId;

    private EventArgument(Set<String> tags, Map<String, Double> measurements) {
      this.tags = tags;
      this.measurements = measurements;
      this.hardwareType = HardwareType.PHYSICAL;
    }

    private EventArgument(Map<String, Double> measurements) {
      this(Set.of(ROSA), measurements);
    }

    Event toEvent() {
      Event event =
          withIncomingEvent(
              instanceId,
              timestamp,
              measurements.entrySet().stream()
                  .map(entry ->
                      new Measurement().withMetricId(entry.getKey()).withValue(entry.getValue()))
                  .toList());
      event.setProductTag(tags);
      event.setAmendmentType(Objects.isNull(amendmentType) ? null : amendmentType);
      event.setRecordDate(recordDate);
      event.setHardwareType(hardwareType);
      event.setSla(sla);
      event.setUsage(usage);
      event.setBillingProvider(billingProvider);
      event.setBillingAccountId(Optional.ofNullable(billingAccountId));
      return event;
    }

    Event toExpectedResolvedEvent() {
      Event event = toEvent();
      String tag = tags.stream().sorted().findFirst().orElseThrow();
      event.setMeasurements(
          event.getMeasurements().stream()
              .map(m ->
                  new Measurement()
                      .withMetricId(m.getMetricId())
                      .withValue(m.getValue())
                      .withProductTag(tag))
              .toList());
      return event;
    }

    EventRecord toRecord() {
      EventRecord eventRecord = new EventRecord(toEvent());
      eventRecord.prePersist();
      return eventRecord;
    }

    EventArgument withInstanceId(String instanceId) {
      this.instanceId = instanceId;
      return this;
    }

    EventArgument withAmendmentType(AmendmentType amendmentType) {
      this.amendmentType = amendmentType;
      return this;
    }

    EventArgument withTimestamp(OffsetDateTime timestamp) {
      this.timestamp = timestamp;
      return this;
    }

    EventArgument withHardwareType(HardwareType hardwareType) {
      this.hardwareType = hardwareType;
      return this;
    }

    EventArgument withSla(Sla sla) {
      this.sla = sla;
      return this;
    }

    EventArgument withUsage(Usage usage) {
      this.usage = usage;
      return this;
    }

    EventArgument withBillingProvider(BillingProvider billingProvider) {
      this.billingProvider = billingProvider;
      return this;
    }

    EventArgument withBillingAccountId(String billingAccountId) {
      this.billingAccountId = billingAccountId;
      return this;
    }
  }

  static EventArgument event(Set<String> tags, Map<String, Double> measurements) {
    return new EventArgument(tags, measurements);
  }

  static EventArgument event(Map<String, Double> measurements) {
    return new EventArgument(measurements);
  }

  static EventArgument deduction(Set<String> tags, Map<String, Double> measurements) {
    return new EventArgument(tags, measurements).withAmendmentType(AmendmentType.DEDUCTION);
  }

  static EventArgument deduction(Map<String, Double> measurements) {
    return new EventArgument(measurements).withAmendmentType(AmendmentType.DEDUCTION);
  }
}
