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
import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE_STATUS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import api.MessageValidators;
import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.RandomUtils;
import org.candlepin.subscriptions.billable.usage.BillableUsage;
import org.candlepin.subscriptions.billable.usage.BillableUsageAggregate;
import org.junit.jupiter.api.Test;

public class ProducerAzureFilterComponentTest extends BaseAzureComponentTest {

  @TestPlanName("producer-azure-filter-TC001")
  @Test
  void shouldIgnoreAwsAggregateAndContinueProcessingAzure() {
    BillableUsageAggregate awsAggregate = givenAwsAggregate();
    BillableUsageAggregate azureAggregate = givenAzureUsage();

    givenAzureUsageContextIsConfigured();

    whenAwsThenAzureAggregatesAreProduced(awsAggregate, azureAggregate);

    thenAzureAggregateSucceeds(azureAggregate);
    thenAwsAggregateHasNoStatus(awsAggregate);
    thenOnlyAzureDependenciesWereCalled();
  }

  private BillableUsageAggregate givenAwsAggregate() {
    BillableUsageAggregate aggregate = givenAzureUsage();
    aggregate.getAggregateKey().setBillingProvider(BillableUsage.BillingProvider.AWS.value());
    aggregate.getAggregateKey().setBillingAccountId(RandomUtils.generateRandom());
    return aggregate;
  }

  private void givenAzureUsageContextIsConfigured() {
    wiremock.setupAzureUsageContext(azureResourceId, billingAccountId);
  }

  private void whenAwsThenAzureAggregatesAreProduced(
      BillableUsageAggregate awsAggregate, BillableUsageAggregate azureAggregate) {
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, orgId, awsAggregate);
    kafkaBridge.produceKafkaMessage(BILLABLE_USAGE_HOURLY_AGGREGATE, orgId, azureAggregate);
  }

  private void thenAzureAggregateSucceeds(BillableUsageAggregate aggregate) {
    assertStatus(aggregate, BillableUsage.Status.SUCCEEDED, null);
    wiremock.verifyAzureUsage(
        azureResourceId, aggregate.getTotalValue().doubleValue(), "vcpu_hours");
  }

  private void thenAwsAggregateHasNoStatus(BillableUsageAggregate aggregate) {
    var statuses =
        kafkaBridge.waitForKafkaMessage(
            BILLABLE_USAGE_STATUS,
            MessageValidators.aggregateMatches(aggregate.getAggregateId()),
            0);
    assertEquals(0, statuses.size(), "An AWS aggregate must not produce a status");
  }

  private void thenOnlyAzureDependenciesWereCalled() {
    assertEquals(
        1,
        wiremock.countAzureUsageContextRequests(),
        "Only the Azure aggregate should call the Contracts API");
    assertTrue(
        wiremock.countRequests("/oauth2/token") <= 1,
        "Only the valid Azure aggregate should request an OAuth token");
    assertEquals(
        1,
        wiremock.countAzureUsageRequests(),
        "Only the Azure aggregate should reach Azure Marketplace");
  }
}
