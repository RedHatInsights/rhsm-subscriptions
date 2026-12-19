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
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.Test;

/**
 * Verifies that a report window keeps its capacity when a renewal adds a newer subscription segment
 * while an older segment still covers the window.
 *
 * <p>Regression test for the defect where a ROSA contract renewal made every report window ending
 * before the new segment's start date lose its prepaid capacity. The capacity query deduplicated to
 * the single most recent segment per subscription number
 * (SubscriptionEntity#byMostRecentSubscription uses a global MAX(start_date) subquery) before
 * applying the report-window date filter (SubscriptionEntity#subscriptionIsActiveBetween). For a
 * window older than the newest segment, the newest segment failed the date filter while the older,
 * covering segment had already been discarded, so the tally service rendered prepaid = min(total,
 * 0) = 0 and on-demand = max(total - 0, 0) = everything.
 *
 * <p>The dedup must instead keep the most recent segment that satisfies the requested report
 * window, so windows covered by an older segment keep reporting its capacity.
 */
public class CapacityReportSegmentsComponentTest extends BaseContractComponentTest {

  private static final double ORIGINAL_CORES_CAPACITY = 8.0;
  private static final double RENEWED_CORES_CAPACITY = 12.0;

  @TestPlanName("capacity-report-segments-TC001")
  @Test
  void shouldReportCapacityForWindowCoveredByOlderSegment() {
    // All dates are relative to "now" so the scenario is month-agnostic: an original segment
    // covering a past report window, and a renewal segment starting after that window ends.
    final OffsetDateTime now = clock.now();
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
    assertEquals(
        ORIGINAL_CORES_CAPACITY,
        maxCapacity(billingAccountId, windowBeginning, windowEnding),
        "Capacity should be reported while only the covering segment exists");

    // Renewal/upsized entitlement: the gateway now returns ONE entitlement whose purchase
    // carries BOTH contract segments for the same subscription number — the still-valid
    // original term (covering the report window) and a new term starting after the window.
    // This mirrors the production renewal sync, where both contracts and both subscription
    // segments survived the merge.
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
    segments.stream()
        .filter(segment -> segment.getStartDate().isEqual(originalSegmentStart))
        .findFirst()
        .ifPresent(originalSegment ->
            assertEquals(
                segmentEnd,
                originalSegment.getEndDate(),
                "Original segment should still cover the window (not end-dated)"));

    // Windows at or after the renewal segment start report the renewed capacity.
    assertEquals(
        RENEWED_CORES_CAPACITY,
        maxCapacity(billingAccountId, renewalSegmentStart, postRenewalEnding),
        "Post-renewal capacity should report the renewed capacity");

    // Windows still covered by the older segment must keep reporting its capacity even after
    // a newer segment exists: the most-recent-segment dedup must not discard the segment that
    // covers the requested report window. (Before the fix this returned 0 / hasData=false for
    // every day of the window, flipping the whole window's usage to on-demand in the frontend.)
    CapacityReportByMetricId coveredWindowReport =
        service.getCapacityReportByMetricId(
            Product.ROSA,
            orgId,
            CORES.toString(),
            windowBeginning,
            windowEnding,
            GranularityType.DAILY,
            null,
            null,
            null,
            billingAccountId);
    assertNotNull(coveredWindowReport.getData(), "Report should return a snapshot per day");
    assertFalse(coveredWindowReport.getData().isEmpty(), "Report should return a snapshot per day");
    for (CapacitySnapshotByMetricId snapshot : coveredWindowReport.getData()) {
      assertEquals(
          ORIGINAL_CORES_CAPACITY,
          snapshot.getValue().doubleValue(),
          "Covered-window capacity should still be reported after the renewal");
      assertTrue(snapshot.getHasData(), "Covered windows should report capacity data");
    }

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
        renewalSegmentStart,
        ORIGINAL_CORES_CAPACITY,
        RENEWED_CORES_CAPACITY);
  }

  /**
   * Same renewal scenario for a subscription with has_unlimited_usage=true: the unlimited branch of
   * the capacity lookup (SubscriptionRepository#findUnlimited) shares the most-recent-segment
   * dedup, so a renewal must not drop unlimited capacity from windows covered by the older segment.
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
   * (prepaid series); returns the maximum reported capacity over the window.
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
    assertNotNull(report.getData(), "Capacity report data should not be null");
    return report.getData().stream()
        .filter(CapacitySnapshotByMetricId::getHasData)
        .mapToDouble(snapshot -> snapshot.getValue().doubleValue())
        .max()
        .orElse(0.0);
  }

  /** Asserts each daily snapshot reports the capacity of the segment effective on that day. */
  private void assertCapacityPerDay(
      CapacityReportByMetricId report,
      OffsetDateTime renewalStart,
      double capacityBefore,
      double capacityAfter) {
    assertNotNull(report.getData(), "Report should return a snapshot per day");
    assertFalse(report.getData().isEmpty(), "Report should return a snapshot per day");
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
   * Requests the same report window for an unlimited subscription; returns true when every daily
   * snapshot in the window reports hasInfiniteQuantity.
   */
  private boolean everySnapshotHasInfiniteQuantity(
      OffsetDateTime beginning, OffsetDateTime ending) {
    CapacityReportByMetricId report =
        service.getCapacityReportByMetricId(
            Product.RHEL, orgId, CORES.toString(), beginning, ending, GranularityType.DAILY, null);
    return report.getData() != null
        && !report.getData().isEmpty()
        && report.getData().stream()
            .allMatch(snapshot ->
                snapshot.getHasInfiniteQuantity() != null && snapshot.getHasInfiniteQuantity());
  }
}
