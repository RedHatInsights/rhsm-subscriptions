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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import api.PartnerEntitlementStubPayloads;
import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.RandomUtils;
import com.redhat.swatch.contract.test.model.CapacityReportByMetricId;
import com.redhat.swatch.contract.test.model.CapacitySnapshotByMetricId;
import com.redhat.swatch.contract.test.model.GranularityType;
import domain.BillingProvider;
import domain.Contract;
import domain.Offering;
import domain.Product;
import domain.Subscription;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.Test;

/**
 * Verifies that a report window keeps its capacity when a renewal adds a newer subscription segment
 * while an older segment still covers the window. Each snapshot day must report the most recent
 * segment active on that day, without double-counting the days where segments overlap.
 */
public class CapacityReportSegmentsComponentTest extends BaseContractComponentTest {

  private static final double ORIGINAL_CORES_CAPACITY = 8.0;
  private static final double RENEWED_CORES_CAPACITY = 12.0;

  @TestPlanName("capacity-report-segments-TC001")
  @Test
  void shouldReportCapacityForWindowCoveredByOlderSegment() {
    // All dates are relative to "now" so the scenario is month-agnostic: an original segment
    // covering a past report window, and a renewal segment starting after that window ends.
    // Normalize to microsecond precision because ContractEntityMapper truncates incoming dates to
    // microseconds before persisting them. With sub-microsecond precision the stored start date
    // would no longer be equal to the fixture date the test filters on below.
    final OffsetDateTime now = clock.now().truncatedTo(ChronoUnit.MICROS);
    final OffsetDateTime originalSegmentStart = now.minusDays(45);
    final OffsetDateTime segmentEnd = now.plusYears(1);
    final OffsetDateTime windowBeginning = now.minusDays(40);
    final OffsetDateTime windowEnding = now.minusDays(10);
    final OffsetDateTime renewalSegmentStart = now.minusDays(5);
    final OffsetDateTime postRenewalEnding = now.minusDays(3);

    final String subscriptionNumber = RandomUtils.generateRandom();
    final String sku = RandomUtils.generateRandom();
    final String billingAccountId = "billing" + RandomUtils.generateRandom();

    Contract originalContract =
        Contract.buildRosaContract(
                orgId, BillingProvider.AWS, Map.of(CORES, ORIGINAL_CORES_CAPACITY), sku)
            .toBuilder()
            .subscriptionNumber(subscriptionNumber)
            .billingAccountId(billingAccountId)
            .startDate(originalSegmentStart)
            .endDate(segmentEnd)
            .build();
    givenOfferingIsSynced(originalContract.getOffering());
    stubPartnerAndSearch(originalContract);

    assertEquals(
        HttpStatus.SC_OK,
        service.syncContractsByOrg(orgId).statusCode(),
        "Initial contract sync should succeed");

    // The report window is fully covered by the original segment: capacity is visible.
    assertDailyCapacity(billingAccountId, windowBeginning, windowEnding, ORIGINAL_CORES_CAPACITY);

    // Renewal entitlement: one purchase carrying both segments for the same subscription
    // number, mirroring the production renewal sync.
    Contract renewalContract =
        originalContract.toBuilder()
            .startDate(renewalSegmentStart)
            .subscriptionMeasurements(Map.of(CORES, RENEWED_CORES_CAPACITY))
            .build();
    stubRenewalEntitlementWithBothSegments(originalContract, renewalContract);

    assertEquals(
        HttpStatus.SC_OK,
        service.syncContractsByOrg(orgId).statusCode(),
        "Renewal contract sync should succeed");

    // The renewal leaves two live segments for the subscription number and does not end-date
    // the original one (production behavior of the partner-gateway merge).
    var segments = service.getSubscriptionsByOrgId(orgId);
    assertEquals(2, segments.size(), "Both subscription segments should exist");
    segments.forEach(segment ->
        assertEquals(
            subscriptionNumber,
            segment.getSubscriptionNumber(),
            "Segments belong to the same subscription number"));
    var originalSegment =
        segments.stream()
            .filter(segment -> segment.getStartDate().isEqual(originalSegmentStart))
            .findFirst()
            .orElseThrow(() ->
                new AssertionError(
                    "Original segment with start date " + originalSegmentStart + " should exist"));
    assertEquals(
        segmentEnd,
        originalSegment.getEndDate(),
        "Original segment should still cover the window (not end-dated)");

    // Windows at or after the renewal segment start report the renewed capacity. The first day
    // of this window is still covered by the original segment (the renewal starts mid-day), so
    // the window mixes values and only the maximum is the renewed capacity.
    assertEquals(
        RENEWED_CORES_CAPACITY,
        maxCapacity(billingAccountId, renewalSegmentStart, postRenewalEnding),
        "Post-renewal capacity should report the renewed capacity");

    // Windows still covered by the older segment must keep reporting its capacity; before the
    // fix these days returned 0 / hasData=false, flipping the window's usage to on-demand.
    assertDailyCapacity(billingAccountId, windowBeginning, windowEnding, ORIGINAL_CORES_CAPACITY);

    // A window spanning the renewal start must report each day with the segment effective
    // on that day: the original capacity before the renewal start, the renewed capacity after.
    assertCapacityPerDay(
        service.getCapacityReportByMetricId(
            Product.ROSA,
            orgId,
            CORES.toString(),
            windowBeginning,
            postRenewalEnding,
            GranularityType.DAILY,
            null,
            null,
            null,
            billingAccountId),
        windowBeginning,
        postRenewalEnding,
        renewalSegmentStart,
        ORIGINAL_CORES_CAPACITY,
        RENEWED_CORES_CAPACITY);
  }

  /**
   * Same renewal scenario for a subscription with has_unlimited_usage=true: a renewal must not drop
   * unlimited capacity from windows covered by the older segment.
   */
  @TestPlanName("capacity-report-segments-TC002")
  @Test
  void shouldReportUnlimitedCapacityForWindowCoveredByOlderSegment() {
    final OffsetDateTime now = clock.now();
    final OffsetDateTime originalSegmentStart = now.minusDays(45);
    final OffsetDateTime segmentEnd = now.plusYears(1);
    final OffsetDateTime windowBeginning = now.minusDays(40);
    final OffsetDateTime windowEnding = now.minusDays(10);
    final OffsetDateTime renewalSegmentStart = now.minusDays(5);
    final OffsetDateTime postRenewalBeginning = now.minusDays(4);
    final OffsetDateTime postRenewalEnding = now.minusDays(3);

    final String subscriptionNumber = RandomUtils.generateRandom();
    final String sku = RandomUtils.generateRandom();

    Offering offering = Offering.buildRhelUnlimitedOffering(sku);
    wiremock.forProductAPI().stubOfferingData(offering);
    assertEquals(
        HttpStatus.SC_OK,
        service.syncOffering(sku).statusCode(),
        "Sync unlimited offering should succeed");

    Subscription originalSegment =
        Subscription.builder()
            .orgId(orgId)
            .product(Product.RHEL)
            .subscriptionNumber(subscriptionNumber)
            .offering(offering)
            .subscriptionMeasurements(Map.of())
            .startDate(originalSegmentStart)
            .endDate(segmentEnd)
            .quantity(1)
            .build();
    assertEquals(
        HttpStatus.SC_OK,
        service.saveSubscriptions(true, originalSegment).statusCode(),
        "Creating original unlimited segment should succeed");

    assertTrue(
        everySnapshotHasInfiniteQuantity(windowBeginning, windowEnding),
        "Covered window should report unlimited capacity before the renewal");

    Subscription renewalSegment =
        originalSegment.toBuilder().startDate(renewalSegmentStart).build();
    assertEquals(
        HttpStatus.SC_OK,
        service.saveSubscriptions(true, renewalSegment).statusCode(),
        "Creating renewal segment should succeed");

    var segments = service.getSubscriptionsByOrgId(orgId);
    assertEquals(2, segments.size(), "Both subscription segments should exist");
    segments.forEach(segment ->
        assertEquals(
            subscriptionNumber,
            segment.getSubscriptionNumber(),
            "Segments belong to the same subscription number"));

    assertTrue(
        everySnapshotHasInfiniteQuantity(windowBeginning, windowEnding),
        "Covered window must keep reporting unlimited capacity after the renewal");
    assertTrue(
        everySnapshotHasInfiniteQuantity(postRenewalBeginning, postRenewalEnding),
        "Post-renewal window should report unlimited capacity");
    assertTrue(
        everySnapshotHasInfiniteQuantity(windowBeginning, postRenewalEnding),
        "Spanning window must report unlimited capacity on every day");
  }

  /**
   * Renewal segment that does not carry the requested metric at all: days after the renewal start
   * must report no capacity for it instead of falling back to the original segment's metric.
   */
  @TestPlanName("capacity-report-segments-TC003")
  @Test
  void shouldNotFallBackToOriginalSegmentWhenRenewalLacksMetric() {
    // Normalize to microsecond precision because ContractEntityMapper truncates incoming dates to
    // microseconds before persisting them.
    final OffsetDateTime now = clock.now().truncatedTo(ChronoUnit.MICROS);
    final OffsetDateTime originalSegmentStart = now.minusDays(45);
    final OffsetDateTime segmentEnd = now.plusYears(1);
    final OffsetDateTime windowBeginning = now.minusDays(40);
    final OffsetDateTime windowEnding = now.minusDays(10);
    final OffsetDateTime renewalSegmentStart = now.minusDays(5);
    final OffsetDateTime postRenewalEnding = now.minusDays(3);

    final String subscriptionNumber = RandomUtils.generateRandom();
    final String sku = RandomUtils.generateRandom();
    final String billingAccountId = "billing" + RandomUtils.generateRandom();

    Contract originalContract =
        Contract.buildRosaContract(
                orgId, BillingProvider.AWS, Map.of(CORES, ORIGINAL_CORES_CAPACITY), sku)
            .toBuilder()
            .subscriptionNumber(subscriptionNumber)
            .billingAccountId(billingAccountId)
            .startDate(originalSegmentStart)
            .endDate(segmentEnd)
            .build();
    givenOfferingIsSynced(originalContract.getOffering());
    stubPartnerAndSearch(originalContract);

    assertEquals(
        HttpStatus.SC_OK,
        service.syncContractsByOrg(orgId).statusCode(),
        "Initial contract sync should succeed");

    assertDailyCapacity(billingAccountId, windowBeginning, windowEnding, ORIGINAL_CORES_CAPACITY);

    // Renewal entitlement carrying only instance hours: the renewal segment has no Cores
    // measurement at all.
    Contract renewalContract =
        originalContract.toBuilder()
            .startDate(renewalSegmentStart)
            .subscriptionMeasurements(Map.of(INSTANCE_HOURS, 4.0))
            .build();
    stubRenewalEntitlementWithBothSegments(originalContract, renewalContract);

    assertEquals(
        HttpStatus.SC_OK,
        service.syncContractsByOrg(orgId).statusCode(),
        "Renewal contract sync should succeed");

    var segments = service.getSubscriptionsByOrgId(orgId);
    assertEquals(2, segments.size(), "Both subscription segments should exist");

    // Windows covered only by the original segment keep reporting its capacity, day by day.
    assertDailyCapacity(billingAccountId, windowBeginning, windowEnding, ORIGINAL_CORES_CAPACITY);

    // The post-renewal window must not fall back to the original segment's Cores capacity: the
    // renewal is the effective segment and it does not carry the requested metric.
    CapacityReportByMetricId postRenewalReport =
        service.getCapacityReportByMetricId(
            Product.ROSA,
            orgId,
            CORES.toString(),
            renewalSegmentStart,
            postRenewalEnding,
            GranularityType.DAILY,
            null,
            null,
            null,
            billingAccountId);
    assertSnapshotCount(postRenewalReport, renewalSegmentStart, postRenewalEnding);
    for (CapacitySnapshotByMetricId snapshot : postRenewalReport.getData()) {
      if (snapshot.getDate().isBefore(renewalSegmentStart)) {
        assertEquals(
            ORIGINAL_CORES_CAPACITY,
            snapshot.getValue().doubleValue(),
            "Days before the renewal start keep the original capacity");
        assertTrue(snapshot.getHasData(), "Days before the renewal start report data");
      } else {
        assertEquals(
            0.0,
            snapshot.getValue().doubleValue(),
            "Post-renewal days must not fall back to the original segment's capacity");
        assertFalse(
            snapshot.getHasData(), "The renewal segment does not report the requested metric");
      }
    }
  }

  /**
   * Same renewal scenario where the renewal segment moves the subscription to a different billing
   * account: days after the renewal start must report no capacity for the original account instead
   * of falling back to the original segment.
   */
  @TestPlanName("capacity-report-segments-TC004")
  @Test
  void shouldNotFallBackToOriginalSegmentWhenRenewalChangesBillingAccount() {
    // Normalize to millisecond precision: saveSubscriptions converts dates to epoch milliseconds.
    final OffsetDateTime now = clock.now().truncatedTo(ChronoUnit.MILLIS);
    final OffsetDateTime originalSegmentStart = now.minusDays(45);
    final OffsetDateTime segmentEnd = now.plusYears(1);
    final OffsetDateTime windowBeginning = now.minusDays(40);
    final OffsetDateTime renewalSegmentStart = now.minusDays(5);
    final OffsetDateTime postRenewalEnding = now.minusDays(3);

    final String subscriptionNumber = RandomUtils.generateRandom();
    final String originalSku = RandomUtils.generateRandom();
    final String renewedSku = RandomUtils.generateRandom();
    final String originalBillingAccountId = "billing" + RandomUtils.generateRandom();
    final String renewedBillingAccountId = "billing" + RandomUtils.generateRandom();

    Subscription originalSegment =
        Subscription.builder()
            .orgId(orgId)
            .product(Product.OPENSHIFT)
            .subscriptionNumber(subscriptionNumber)
            .offering(Offering.buildOpenShiftOffering(originalSku, ORIGINAL_CORES_CAPACITY, null))
            .subscriptionMeasurements(Map.of(CORES, ORIGINAL_CORES_CAPACITY))
            .startDate(originalSegmentStart)
            .endDate(segmentEnd)
            .billingProvider(BillingProvider.AWS)
            .billingAccountId(originalBillingAccountId)
            .quantity(1)
            .build();
    givenOfferingIsSynced(originalSegment.getOffering());
    assertEquals(
        HttpStatus.SC_OK,
        service.saveSubscriptions(true, originalSegment).statusCode(),
        "Creating original segment should succeed");

    Subscription renewalSegment =
        Subscription.builder()
            .orgId(orgId)
            .product(Product.OPENSHIFT)
            .subscriptionNumber(subscriptionNumber)
            .offering(Offering.buildOpenShiftOffering(renewedSku, RENEWED_CORES_CAPACITY, null))
            .subscriptionMeasurements(Map.of(CORES, RENEWED_CORES_CAPACITY))
            .startDate(renewalSegmentStart)
            .endDate(segmentEnd)
            .billingProvider(BillingProvider.AWS)
            .billingAccountId(renewedBillingAccountId)
            .quantity(1)
            .build();
    givenOfferingIsSynced(renewalSegment.getOffering());
    assertEquals(
        HttpStatus.SC_OK,
        service.saveSubscriptions(true, renewalSegment).statusCode(),
        "Creating renewal segment should succeed");

    // Requesting the original account: days before the renewal start report the original
    // capacity. Days on/after it report no data (the effective segment belongs to another
    // account) instead of falling back to the original segment's capacity.
    CapacityReportByMetricId report =
        service.getCapacityReportByMetricId(
            Product.OPENSHIFT,
            orgId,
            CORES.toString(),
            windowBeginning,
            postRenewalEnding,
            GranularityType.DAILY,
            null,
            null,
            null,
            originalBillingAccountId);
    assertSnapshotCount(report, windowBeginning, postRenewalEnding);
    for (CapacitySnapshotByMetricId snapshot : report.getData()) {
      if (snapshot.getDate().isBefore(renewalSegmentStart)) {
        assertEquals(
            ORIGINAL_CORES_CAPACITY,
            snapshot.getValue().doubleValue(),
            "Days covered by the original account's segment keep reporting its capacity");
        assertTrue(snapshot.getHasData(), "Days covered by the original segment report data");
      } else {
        assertEquals(
            0.0,
            snapshot.getValue().doubleValue(),
            "Post-renewal days must not fall back to the original account's capacity");
        assertFalse(
            snapshot.getHasData(), "The renewal segment belongs to another billing account");
      }
    }

    // Sanity check: requesting the renewed account reports the renewed capacity on the
    // post-renewal days (and no data before the renewal start).
    CapacityReportByMetricId renewedAccountReport =
        service.getCapacityReportByMetricId(
            Product.OPENSHIFT,
            orgId,
            CORES.toString(),
            windowBeginning,
            postRenewalEnding,
            GranularityType.DAILY,
            null,
            null,
            null,
            renewedBillingAccountId);
    assertSnapshotCount(renewedAccountReport, windowBeginning, postRenewalEnding);
    for (CapacitySnapshotByMetricId snapshot : renewedAccountReport.getData()) {
      if (snapshot.getDate().isBefore(renewalSegmentStart)) {
        assertFalse(
            snapshot.getHasData(),
            "Days before the renewal start have no capacity for the renewed account");
      } else {
        assertEquals(
            RENEWED_CORES_CAPACITY,
            snapshot.getValue().doubleValue(),
            "Post-renewal days report the renewed account's capacity");
        assertTrue(snapshot.getHasData(), "Post-renewal days report data for the renewed account");
      }
    }
  }

  /**
   * Same renewal scenario where the renewal segment carries no measurements at all, the shape
   * marketplace renewals have in production: days after the renewal start must report no capacity
   * instead of falling back to the original segment.
   */
  @TestPlanName("capacity-report-segments-TC005")
  @Test
  void shouldNotFallBackToOriginalSegmentWhenRenewalHasNoMeasurements() {
    final OffsetDateTime now = clock.now().truncatedTo(ChronoUnit.MILLIS);
    final OffsetDateTime originalSegmentStart = now.minusDays(45);
    final OffsetDateTime segmentEnd = now.plusYears(1);
    final OffsetDateTime windowBeginning = now.minusDays(40);
    final OffsetDateTime windowEnding = now.minusDays(10);
    final OffsetDateTime renewalSegmentStart = now.minusDays(5);
    final OffsetDateTime postRenewalEnding = now.minusDays(3);

    final String subscriptionNumber = RandomUtils.generateRandom();
    final String sku = RandomUtils.generateRandom();
    final String billingAccountId = "billing" + RandomUtils.generateRandom();

    Contract originalContract =
        Contract.buildRosaContract(
                orgId, BillingProvider.AWS, Map.of(CORES, ORIGINAL_CORES_CAPACITY), sku)
            .toBuilder()
            .subscriptionNumber(subscriptionNumber)
            .billingAccountId(billingAccountId)
            .startDate(originalSegmentStart)
            .endDate(segmentEnd)
            .build();
    givenOfferingIsSynced(originalContract.getOffering());
    stubPartnerAndSearch(originalContract);

    assertEquals(
        HttpStatus.SC_OK,
        service.syncContractsByOrg(orgId).statusCode(),
        "Initial contract sync should succeed");

    assertDailyCapacity(billingAccountId, windowBeginning, windowEnding, ORIGINAL_CORES_CAPACITY);

    // Renewal entitlement whose segment carries no measurements at all.
    Contract renewalContract =
        originalContract.toBuilder()
            .startDate(renewalSegmentStart)
            .subscriptionMeasurements(Map.of())
            .build();
    stubRenewalEntitlementWithBothSegments(originalContract, renewalContract);

    assertEquals(
        HttpStatus.SC_OK,
        service.syncContractsByOrg(orgId).statusCode(),
        "Renewal contract sync should succeed");

    var segments = service.getSubscriptionsByOrgId(orgId);
    assertEquals(2, segments.size(), "Both subscription segments should exist");

    // Windows covered only by the original segment keep reporting its capacity, day by day.
    assertDailyCapacity(billingAccountId, windowBeginning, windowEnding, ORIGINAL_CORES_CAPACITY);

    // The post-renewal window must not fall back to the original segment's capacity: the renewal
    // is the effective segment and it carries no measurements at all.
    CapacityReportByMetricId postRenewalReport =
        service.getCapacityReportByMetricId(
            Product.ROSA,
            orgId,
            CORES.toString(),
            renewalSegmentStart,
            postRenewalEnding,
            GranularityType.DAILY,
            null,
            null,
            null,
            billingAccountId);
    assertSnapshotCount(postRenewalReport, renewalSegmentStart, postRenewalEnding);
    for (CapacitySnapshotByMetricId snapshot : postRenewalReport.getData()) {
      if (snapshot.getDate().isBefore(renewalSegmentStart)) {
        assertEquals(
            ORIGINAL_CORES_CAPACITY,
            snapshot.getValue().doubleValue(),
            "Days before the renewal start keep the original capacity");
        assertTrue(snapshot.getHasData(), "Days before the renewal start report data");
      } else {
        assertEquals(
            0.0,
            snapshot.getValue().doubleValue(),
            "Post-renewal days must not fall back to the original segment's capacity");
        assertFalse(snapshot.getHasData(), "The renewal segment carries no measurements at all");
      }
    }
  }

  /**
   * Stubs the partner gateway with a single AWS entitlement whose purchase carries both contract
   * segments (original term + renewal term), the shape the gateway sends on renewal. Processing
   * both segments together is what leaves the original subscription segment un-end-dated.
   */
  private void stubRenewalEntitlementWithBothSegments(Contract original, Contract renewal) {
    Map<String, Object> entitlement = new HashMap<>();
    entitlement.put("rhAccountId", orgId);
    entitlement.put("sourcePartner", "aws_marketplace");
    entitlement.put(
        "entitlementDates", PartnerEntitlementStubPayloads.buildEntitlementDates(original));
    Map<String, Object> partnerIdentities = new HashMap<>();
    partnerIdentities.put("awsCustomerId", renewal.getCustomerId());
    partnerIdentities.put("customerAwsAccountId", renewal.getBillingAccountId());
    partnerIdentities.put("sellerAccountId", renewal.getSellerAccountId());
    entitlement.put("partnerIdentities", partnerIdentities);
    entitlement.put(
        "purchase",
        Map.of(
            "vendorProductCode",
            renewal.getProductCode(),
            "contracts",
            List.of(
                PartnerEntitlementStubPayloads.buildClosedContractSegment(original),
                PartnerEntitlementStubPayloads.buildCurrentContractSegment(renewal))));
    entitlement.put("rhEntitlements", PartnerEntitlementStubPayloads.buildRhEntitlements(renewal));

    wiremock
        .forPartnerAPI()
        .stubPartnerSubscriptionsWithRawEntitlements(orgId, List.of(), List.of(entitlement));
  }

  /**
   * Mirrors the report-window request the tally service issues for the frontend usage graph
   * (prepaid series) and returns the maximum reported capacity over the window.
   */
  private double maxCapacity(
      String billingAccountId, OffsetDateTime beginning, OffsetDateTime ending) {
    CapacityReportByMetricId report =
        service.getCapacityReportByMetricId(
            Product.ROSA,
            orgId,
            CORES.toString(),
            beginning,
            ending,
            GranularityType.DAILY,
            null,
            null,
            null,
            billingAccountId);
    assertSnapshotCount(report, beginning, ending);
    return report.getData().stream()
        .filter(CapacitySnapshotByMetricId::getHasData)
        .mapToDouble(snapshot -> snapshot.getValue().doubleValue())
        .max()
        .orElse(0.0);
  }

  /** Asserts the report contains one snapshot for every requested day. */
  private static void assertSnapshotCount(
      CapacityReportByMetricId report, OffsetDateTime beginning, OffsetDateTime ending) {
    assertNotNull(report.getData(), "Report should return a snapshot per day");
    assertEquals(
        expectedDailyDates(beginning, ending),
        snapshotDates(report),
        "Report should return one snapshot for every requested day");
  }

  private static List<LocalDate> expectedDailyDates(
      OffsetDateTime beginning, OffsetDateTime ending) {
    return beginning.toLocalDate().datesUntil(ending.toLocalDate().plusDays(1)).toList();
  }

  private static List<LocalDate> snapshotDates(CapacityReportByMetricId report) {
    return report.getData().stream().map(snapshot -> snapshot.getDate().toLocalDate()).toList();
  }

  private void assertDailyCapacity(
      String billingAccountId, OffsetDateTime beginning, OffsetDateTime ending, double expected) {
    var report =
        service.getCapacityReportByMetricId(
            Product.ROSA,
            orgId,
            CORES.toString(),
            beginning,
            ending,
            GranularityType.DAILY,
            null,
            null,
            null,
            billingAccountId);
    assertSnapshotCount(report, beginning, ending);
    for (CapacitySnapshotByMetricId snapshot : report.getData()) {
      assertEquals(
          expected,
          snapshot.getValue().doubleValue(),
          "Every day should report the expected capacity");
      assertTrue(snapshot.getHasData(), "Every day of the window reports data");
    }
  }

  /** Asserts each daily snapshot reports the capacity of the segment effective on that day. */
  private void assertCapacityPerDay(
      CapacityReportByMetricId report,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      OffsetDateTime renewalStart,
      double capacityBefore,
      double capacityAfter) {
    assertSnapshotCount(report, beginning, ending);
    for (CapacitySnapshotByMetricId snapshot : report.getData()) {
      double expectedCapacity =
          snapshot.getDate().isBefore(renewalStart) ? capacityBefore : capacityAfter;
      assertEquals(
          expectedCapacity,
          snapshot.getValue().doubleValue(),
          "Each day should report the capacity of the segment effective on that day");
      assertTrue(snapshot.getHasData(), "Every day of the window is covered by a segment");
    }
  }

  /**
   * Requests the same report window for an unlimited subscription and returns true when every daily
   * snapshot in the window reports hasInfiniteQuantity.
   */
  private boolean everySnapshotHasInfiniteQuantity(
      OffsetDateTime beginning, OffsetDateTime ending) {
    CapacityReportByMetricId report =
        service.getCapacityReportByMetricId(
            Product.RHEL, orgId, CORES.toString(), beginning, ending, GranularityType.DAILY, null);
    return report.getData() != null
        && snapshotDates(report).equals(expectedDailyDates(beginning, ending))
        && report.getData().stream()
            .allMatch(snapshot ->
                snapshot.getHasInfiniteQuantity() != null && snapshot.getHasInfiniteQuantity());
  }
}
