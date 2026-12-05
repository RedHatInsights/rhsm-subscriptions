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

import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE;
import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE_STATUS;
import static com.redhat.swatch.component.tests.utils.Topics.TALLY;
import static domain.Product.ROSA;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static utils.BillableUsageAggregateHelper.buildBillableUsageAggregate;

import api.BillableUsageDatabaseService;
import api.MessageValidators;
import com.redhat.swatch.billable.usage.openapi.model.TallyRemittance;
import com.redhat.swatch.component.tests.api.SwatchDatabase;
import com.redhat.swatch.component.tests.api.TestPlanName;
import domain.BillingProvider;
import domain.ContractStub;
import domain.RemittanceErrorCode;
import domain.RemittanceStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.candlepin.subscriptions.billable.usage.BillableUsage;
import org.candlepin.subscriptions.billable.usage.TallySummary;
import org.junit.jupiter.api.Test;
import utils.TallySummaryBuilder;

public class BillableUsageStatusComponentTest extends BaseBillableUsageComponentTest {

  @SwatchDatabase
  static BillableUsageDatabaseService swatchDatabase = new BillableUsageDatabaseService();

  private static final double VALUE = 8.0;
  private static final String LICENSE_A = "arn:aws:license-manager:1:license:a";
  private static final String LICENSE_B = "arn:aws:license-manager:1:license:b";

  @Test
  @TestPlanName("billable-usage-status-TC001")
  void shouldAlignRemittanceLicensesWhenStatusHasLicenseId() {
    // Given: two pending remittances for the same billing account (same hourly
    // aggregate key), stamped with different licenses as contracts change
    BillableUsage usageA = givenPendingRemittanceWithLicense(LICENSE_A, VALUE);
    BillableUsage usageB = givenPendingRemittanceWithLicense(LICENSE_B, VALUE * 2);

    // When: status arrives with the final metering license
    whenStatusUpdateIsSent(
        BillableUsage.Status.SUCCEEDED,
        null,
        OffsetDateTime.now(ZoneOffset.UTC),
        List.of(usageA.getUuid().toString(), usageB.getUuid().toString()),
        LICENSE_B);

    // Then: both remittances succeed and share that license
    var remittanceA = thenRemittanceStatusIs(usageA, RemittanceStatus.SUCCEEDED);
    var remittanceB = thenRemittanceStatusIs(usageB, RemittanceStatus.SUCCEEDED);
    assertEquals(LICENSE_B, remittanceA.getLicenseId(), "Remittance A license should match status");
    assertEquals(LICENSE_B, remittanceB.getLicenseId(), "Remittance B license should match status");
  }

  @Test
  @TestPlanName("billable-usage-status-TC002")
  void shouldClearRemittanceLicenseWhenStatusLicenseIsNull() {
    // Given: a pending remittance stamped with a license
    BillableUsage usage = givenPendingRemittanceWithLicense(LICENSE_A, VALUE);

    // When: status arrives without a licenseId
    whenStatusUpdateIsSent(
        BillableUsage.Status.SUCCEEDED,
        null,
        OffsetDateTime.now(ZoneOffset.UTC),
        List.of(usage.getUuid().toString()),
        null);

    // Then: status updates and remittance license mirrors the status payload
    var remittance = thenRemittanceStatusIs(usage, RemittanceStatus.SUCCEEDED);
    assertNull(remittance.getLicenseId(), "Remittance license should be cleared");
  }

  @Test
  @TestPlanName("billable-usage-status-TC003")
  void shouldUpdateRemittanceWithSucceededStatus() {
    // Given: a pending remittance exists
    BillableUsage billableUsage = givenPendingRemittanceExists();
    Instant createdAt = swatchDatabase.getLastModified(billableUsage.getUuid());
    OffsetDateTime expectedBilledOnTime = OffsetDateTime.now(ZoneOffset.UTC);

    // When: status update with SUCCEEDED is published
    whenStatusUpdateIsSent(
        BillableUsage.Status.SUCCEEDED,
        null,
        expectedBilledOnTime,
        List.of(billableUsage.getUuid().toString()),
        null);

    // Then: remittance is SUCCEEDED with billedOn populated
    var remittance = thenRemittanceStatusIs(billableUsage, RemittanceStatus.SUCCEEDED);
    thenBilledOnIsNear(remittance, expectedBilledOnTime);
    assertTrue(
        swatchDatabase.getLastModified(billableUsage.getUuid()).isAfter(createdAt),
        "Status update should advance the database-generated last_modified timestamp");
  }

  @Test
  @TestPlanName("billable-usage-status-TC004")
  void shouldUpdateRemittanceWithFailedStatus() {
    // Given: a pending remittance exists
    BillableUsage billableUsage = givenPendingRemittanceExists();

    // When: status update with FAILED is published
    whenStatusUpdateIsSent(
        BillableUsage.Status.FAILED,
        BillableUsage.ErrorCode.SUBSCRIPTION_NOT_FOUND,
        null,
        List.of(billableUsage.getUuid().toString()),
        null);

    // Then: remittance is FAILED with the expected error code
    var remittance = thenRemittanceStatusIs(billableUsage, RemittanceStatus.FAILED);
    thenErrorCodeIs(remittance, RemittanceErrorCode.SUBSCRIPTION_NOT_FOUND.name());
  }

  @Test
  @TestPlanName("billable-usage-status-TC005")
  void shouldNotUpdateSucceededRemittanceWhenFailedStatusArrives() {
    // Given: a remittance has succeeded
    BillableUsage billableUsage = givenPendingRemittanceExists();
    BillableUsage pendingProbe = givenPendingRemittanceExists(VALUE * 2);
    OffsetDateTime billedOn = OffsetDateTime.now(ZoneOffset.UTC);
    whenStatusUpdateIsSent(
        BillableUsage.Status.SUCCEEDED,
        null,
        billedOn,
        List.of(billableUsage.getUuid().toString()),
        null);
    thenRemittanceStatusIs(billableUsage, RemittanceStatus.SUCCEEDED);

    // When: a later FAILED status is sent
    whenStatusUpdateIsSent(
        BillableUsage.Status.FAILED,
        BillableUsage.ErrorCode.MARKETPLACE_RATE_LIMIT,
        null,
        List.of(billableUsage.getUuid().toString(), pendingProbe.getUuid().toString()),
        null);

    // The pending probe is updated by the same message, confirming consumer processing.
    thenRemittanceStatusIs(pendingProbe, RemittanceStatus.FAILED);

    // Then: the finalized remittance remains SUCCEEDED and its success details are preserved
    var remittance = thenRemittanceStatusIs(billableUsage, RemittanceStatus.SUCCEEDED);
    thenBilledOnIsNear(remittance, billedOn);
    assertNull(remittance.getErrorCode(), "Failed status update should not set an error code");
  }

  @Test
  @TestPlanName("billable-usage-status-TC006")
  void shouldNotUpdateFailedRemittanceWhenSucceededStatusArrives() {
    // Given: a remittance has failed
    BillableUsage billableUsage = givenPendingRemittanceExists();
    BillableUsage pendingProbe = givenPendingRemittanceExists(VALUE * 2);
    whenStatusUpdateIsSent(
        BillableUsage.Status.FAILED,
        BillableUsage.ErrorCode.MARKETPLACE_RATE_LIMIT,
        null,
        List.of(billableUsage.getUuid().toString()),
        null);
    thenRemittanceStatusIs(billableUsage, RemittanceStatus.FAILED);

    // When: a later SUCCEEDED status is sent
    whenStatusUpdateIsSent(
        BillableUsage.Status.SUCCEEDED,
        null,
        OffsetDateTime.now(ZoneOffset.UTC),
        List.of(billableUsage.getUuid().toString(), pendingProbe.getUuid().toString()),
        null);

    // The pending probe is updated by the same message, confirming consumer processing.
    thenRemittanceStatusIs(pendingProbe, RemittanceStatus.SUCCEEDED);

    // Then: the finalized remittance remains FAILED and its failure details are preserved
    var remittance = thenRemittanceStatusIs(billableUsage, RemittanceStatus.FAILED);
    thenErrorCodeIs(remittance, RemittanceErrorCode.MARKETPLACE_RATE_LIMIT.name());
    assertNull(remittance.getBilledOn(), "Succeeded status update should not set billedOn");
  }

  private BillableUsage givenPendingRemittanceExists() {
    givenNoContractCoverageForProduct(ROSA);
    whenRosaTallyIsSent(VALUE);

    double expectedValue = VALUE * ROSA.getBillingFactor(CORES);
    List<BillableUsage> billableUsages =
        kafkaBridge.waitForKafkaMessage(
            BILLABLE_USAGE,
            MessageValidators.billableUsageMatchesWithValue(orgId, ROSA, expectedValue),
            1);
    return thenPendingRemittanceExists(billableUsages);
  }

  private BillableUsage givenPendingRemittanceExists(double currentTotal) {
    givenNoContractCoverageForProduct(ROSA);
    TallySummary tallySummary = whenRosaTallyIsSent(currentTotal);
    List<BillableUsage> billableUsages =
        kafkaBridge.waitForKafkaMessage(
            BILLABLE_USAGE, MessageValidators.billableUsageMatchesTallyId(tallySummary), 1);
    return thenPendingRemittanceExists(billableUsages);
  }

  private BillableUsage thenPendingRemittanceExists(List<BillableUsage> billableUsages) {
    assertEquals(1, billableUsages.size(), "Expected exactly 1 billable usage message");
    BillableUsage usage = billableUsages.getFirst();
    thenRemittanceStatusIs(usage, RemittanceStatus.PENDING);
    return usage;
  }

  private BillableUsage givenPendingRemittanceWithLicense(String licenseId, double tallyValue) {
    OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).minusMonths(1);
    OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC).plusYears(1);
    contractsWiremock
        .forContractsAPI()
        .stubContracts(orgId, ROSA, List.of(new ContractStub(start, end, Map.of(), licenseId)));

    TallySummary tallySummary = whenRosaTallyIsSent(tallyValue);
    UUID tallyId = tallySummary.getTallySnapshots().getFirst().getId();
    var remittance = thenRemittanceStatusIs(tallyId, RemittanceStatus.PENDING);
    assertEquals(licenseId, remittance.getLicenseId(), "Remittance license mismatch");

    List<BillableUsage> billableUsages =
        kafkaBridge.waitForKafkaMessage(
            BILLABLE_USAGE, MessageValidators.billableUsageMatchesTallyId(tallySummary), 1);
    assertEquals(1, billableUsages.size(), "Expected exactly 1 billable usage for tally");
    return billableUsages.getFirst();
  }

  private TallySummary whenRosaTallyIsSent(double tallyValue) {
    TallySummary tallySummary =
        TallySummaryBuilder.buildTallySummary(
            orgId,
            ROSA.getName(),
            CORES.toString(),
            tallyValue,
            BillingProvider.AWS,
            billingAccountId);
    kafkaBridge.produceKafkaMessage(TALLY, tallySummary);
    return tallySummary;
  }

  private void whenStatusUpdateIsSent(
      BillableUsage.Status status,
      BillableUsage.ErrorCode errorCode,
      OffsetDateTime billedOn,
      List<String> remittanceUuids,
      String licenseId) {
    kafkaBridge.produceKafkaMessage(
        BILLABLE_USAGE_STATUS,
        buildBillableUsageAggregate(
            orgId,
            ROSA.getName(),
            CORES.toString(),
            billingAccountId,
            status,
            errorCode,
            billedOn,
            remittanceUuids,
            licenseId));
  }

  private void thenBilledOnIsNear(TallyRemittance remittance, OffsetDateTime expectedTime) {
    assertNotNull(remittance.getBilledOn(), "billedOn field should be present");
    Duration timeDiff = Duration.between(expectedTime, remittance.getBilledOn()).abs();
    assertTrue(
        timeDiff.toSeconds() <= 1,
        String.format(
            "billedOn timestamp %s should be within 1 second of expected time %s",
            remittance.getBilledOn(), expectedTime));
  }

  private void thenErrorCodeIs(TallyRemittance remittance, String expectedErrorCode) {
    assertNotNull(remittance.getErrorCode(), "errorCode field should be present");
    assertEquals(
        expectedErrorCode,
        remittance.getErrorCode(),
        String.format(
            "Expected error code '%s' but got '%s'", expectedErrorCode, remittance.getErrorCode()));
  }
}
