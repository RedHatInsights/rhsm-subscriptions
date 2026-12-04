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

import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE_HOURLY_AGGREGATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.AwaitilitySettings;
import com.redhat.swatch.component.tests.utils.AwaitilityUtils;
import java.math.BigDecimal;
import java.time.Duration;
import org.candlepin.subscriptions.billable.usage.BillableUsage.ErrorCode;
import org.candlepin.subscriptions.billable.usage.BillableUsage.Status;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

public class ApiMarketplaceAzureComponentTest extends BaseAzureComponentTest {

  @TestPlanName("producer-azure-marketplace-TC002")
  @Test
  public void testAzureMarketplaceTakesTooLongToRespond() {
    // Setup
    var usage = givenAzureUsage();

    // Setup Azure Wiremock endpoints
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);
    wiremock.setupAzureSendUsageTakesTooLong(azureResourceId);

    // Send billable usage message to Kafka
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, usage);

    // Verify Azure usage endpoint was retried (initial attempt + configured retries)
    var expectedRequests = expectedRequestsAfterRetries("AZURE_SEND_RETRIES");
    AwaitilityUtils.untilAsserted(
        () -> {
          int actualCallCount = wiremock.countAzureUsageRequests();
          assertEquals(
              expectedRequests,
              actualCallCount,
              "Expected "
                  + expectedRequests
                  + " calls (1 initial + retries), but found "
                  + actualCallCount);
        },
        AwaitilitySettings.usingTimeout(Duration.ofSeconds(40)));
    // Verify status topic shows "failed"
    assertStatus(usage, Status.FAILED, ErrorCode.UNKNOWN);
  }

  @TestPlanName("producer-azure-marketplace-TC003")
  @Test
  void shouldReportAlreadySubmittedUsageAsSuccessful() {
    var usage = givenAzureUsage();
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);
    wiremock.setupAzureMarketplaceError(azureResourceId, 409);

    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, usage);

    assertNotNull(assertStatus(usage, Status.SUCCEEDED, null).getBilledOn());
    assertEquals(1, wiremock.countAzureUsageRequests());
    service.logs().assertContains("WARN", "Azure Marketplace returned usage status=Duplicate");
  }

  @TestPlanName("producer-azure-marketplace-TC004")
  @Test
  @Tag("unhappy")
  void shouldReportMarketplaceRateLimitAfterRetries() {
    var usage = givenAzureUsage();
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);
    wiremock.setupAzureMarketplaceError(azureResourceId, 429);

    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, usage);

    assertStatus(usage, Status.FAILED, ErrorCode.MARKETPLACE_RATE_LIMIT);
    assertEquals(
        expectedRequestsAfterRetries("AZURE_SEND_RETRIES"), wiremock.countAzureUsageRequests());
  }

  @TestPlanName("producer-azure-marketplace-TC007")
  @Test
  @Tag("unhappy")
  void shouldReportRejectedUsageAsFailed() {
    var usage = givenAzureUsage();
    usage.setTotalValue(BigDecimal.ZERO);
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);
    wiremock.setupAzureMarketplaceError(azureResourceId, 400);

    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, usage);

    assertStatus(usage, Status.FAILED, ErrorCode.UNKNOWN);
    assertEquals(1, wiremock.countAzureUsageRequests());
    wiremock.verifyAzureUsage(azureResourceId, 0.0, "vcpu_hours");
  }
}
