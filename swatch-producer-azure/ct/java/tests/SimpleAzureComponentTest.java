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

import static api.AzureTestHelper.createUsageAggregate;
import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE_HOURLY_AGGREGATE;
import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE_STATUS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import api.MessageValidators;
import com.redhat.swatch.component.tests.api.TestPlanName;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.candlepin.subscriptions.billable.usage.BillableUsage.ErrorCode;
import org.candlepin.subscriptions.billable.usage.BillableUsage.Status;
import org.candlepin.subscriptions.billable.usage.BillableUsageAggregate;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

public class SimpleAzureComponentTest extends BaseAzureComponentTest {

  /** Verify billable usage sent to Azure with Succeeded status */
  @TestPlanName("producer-azure-usage-TC001")
  @Test
  public void testValidAzureUsageMessages() {
    var usage = givenAzureUsage();
    usage.setWindowTimestamp(OffsetDateTime.now(ZoneOffset.UTC).minusHours(23));
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);

    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, usage);

    assertNotNull(assertStatus(usage, Status.SUCCEEDED, null).getBilledOn());
    wiremock.verifyAzureUsage(azureResourceId, usage.getTotalValue().doubleValue(), "vcpu_hours");
  }

  /** Verify billable usage with invalid timestamp format is handled properly */
  @Test
  @Tag("unhappy")
  public void testInvalidAzureUsageMessagesWrongDateFormat() {
    // Setup
    String productId = "rhel-for-x86-els-payg-addon";
    String metricId = "vCPUs";
    String billingAccountId = UUID.randomUUID().toString();
    String azureResourceId = UUID.randomUUID().toString();
    String orgId = "123456";
    double totalValue = 2.0;

    BillableUsageAggregate aggregate =
        createUsageAggregate(productId, billingAccountId, metricId, totalValue, orgId);

    Map<String, Object> aggregateMap = new java.util.HashMap<>();
    aggregateMap.put("totalValue", aggregate.getTotalValue());
    // Inject malformed field
    aggregateMap.put("windowTimestamp", "testerday");
    aggregateMap.put("aggregateId", aggregate.getAggregateId());
    aggregateMap.put("aggregateKey", aggregate.getAggregateKey());
    aggregateMap.put("snapshotDates", aggregate.getSnapshotDates());
    aggregateMap.put("status", aggregate.getStatus());
    aggregateMap.put("errorCode", aggregate.getErrorCode());
    aggregateMap.put("billedOn", aggregate.getBilledOn());
    aggregateMap.put("remittanceUuids", aggregate.getRemittanceUuids());

    // Send malformed billable usage message to Kafka
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, aggregateMap);

    // Wait for a status message (if any) and verify it contains the billing account ID
    // The status could be "failed", "error", or the message might not be sent at all
    kafkaBridge.waitForKafkaMessage(BILLABLE_USAGE_STATUS, MessageValidators.alwaysMatch(), 0);

    // Verify that no usage was sent to Azure
    wiremock.verifyNoAzureUsage(azureResourceId);
  }

  /** Verify null usage message is handled properly */
  @Test
  @Tag("unhappy")
  public void testNullUsageMessage() {
    // Setup
    String productId = "rhel-for-x86-els-payg-addon";
    String metricId = "vCPUs";
    String billingAccountId = UUID.randomUUID().toString();
    String azureResourceId = UUID.randomUUID().toString();
    String orgId = "123456";
    double totalValue = 2.0;
    String dimension = "vcpu_hours";

    // Setup Azure Wiremock endpoints
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);

    // Step 1: Send billable usage with null message
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, Map.of());

    // The message should not have been sent at all
    kafkaBridge.waitForKafkaMessage(BILLABLE_USAGE_STATUS, MessageValidators.alwaysMatch(), 0);

    // Verify that no usage was sent to Azure
    wiremock.verifyNoAzureUsage();

    // Step 2: Send valid billable usage message to Kafka
    BillableUsageAggregate aggregateData =
        createUsageAggregate(productId, billingAccountId, metricId, totalValue, orgId);
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, aggregateData);

    // Verify status topic shows "succeeded"
    kafkaBridge.waitForKafkaMessage(
        BILLABLE_USAGE_STATUS,
        MessageValidators.aggregateMatches(billingAccountId, Status.SUCCEEDED),
        1);

    // Verify Azure usage was sent to Azure
    wiremock.verifyAzureUsage(azureResourceId, totalValue, dimension);
  }

  @TestPlanName("producer-azure-contracts-TC001")
  @Test
  @Tag("unhappy")
  public void testSubscriptionNotFound() {
    var usage = givenAzureUsage();
    wiremock.setupAzureUsageContextToReturnSubscriptionNotFound(billingAccountId);

    assertContractsFailure(usage, ErrorCode.SUBSCRIPTION_NOT_FOUND);
    service.logs().assertContains("Subscription not found", usage.getAggregateId().toString());
  }

  @TestPlanName("producer-azure-contracts-TC002")
  @Test
  @Tag("unhappy")
  void shouldReportTerminatedSubscription() {
    var usage = givenAzureUsage();
    wiremock.setupAzureUsageContextError(billingAccountId, 404, Map.of("code", "CONTRACTS1005"));

    assertContractsFailure(usage, ErrorCode.SUBSCRIPTION_TERMINATED);
  }

  @TestPlanName("producer-azure-contracts-TC003")
  @Test
  @Tag("unhappy")
  void shouldReportOldUsageAsInactiveWhenSubscriptionIsMissing() {
    var usage = givenAzureUsage();
    var oldSnapshot = snapshotOutsideAzureUsageWindow();
    usage.setWindowTimestamp(oldSnapshot);
    usage.setSnapshotDates(Set.of(oldSnapshot));
    wiremock.setupAzureUsageContextToReturnSubscriptionNotFound(billingAccountId);

    assertContractsFailure(usage, ErrorCode.INACTIVE);
  }

  @TestPlanName("producer-azure-contracts-TC005")
  @Test
  @Tag("unhappy")
  void shouldReportUsageContextLookupFailureAfterRetries() {
    var usage = givenAzureUsage();
    wiremock.setupAzureUsageContextError(billingAccountId, 500, Map.of("message", "Server error"));

    assertContractsFailure(usage, ErrorCode.USAGE_CONTEXT_LOOKUP);
    assertEquals(
        expectedRequestsAfterRetries("AZURE_USAGE_CONTEXT_LOOKUP_RETRIES"),
        wiremock.countAzureUsageContextRequests());
  }

  private void assertContractsFailure(BillableUsageAggregate usage, ErrorCode errorCode) {
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, usage);

    assertStatus(usage, Status.FAILED, errorCode);
    assertEquals(0, wiremock.countRequests("/oauth2/token"));
    assertEquals(0, wiremock.countAzureUsageRequests());
  }
}
