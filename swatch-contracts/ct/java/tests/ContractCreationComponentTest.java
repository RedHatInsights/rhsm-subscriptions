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

import static api.PartnerApiStubs.PartnerSubscriptionsStubRequest.forContract;
import static domain.Contract.buildRosaContract;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.AwaitilityUtils;
import com.redhat.swatch.configuration.registry.MetricId;
import domain.BillingProvider;
import domain.Contract;
import domain.Offering;
import io.restassured.response.Response;
import java.util.Map;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.Test;

public class ContractCreationComponentTest extends BaseContractComponentTest {

  private static final double DEFAULT_CAPACITY = 10.0;
  private static final double INSTANCE_HOURS_CAPACITY = 18.0;

  @TestPlanName("contracts-creation-TC001")
  @Test
  void shouldProcessValidPaygContractWithOneDimensionForAwsMarketplace() {
    // Given: A valid PAYG contract with one valid dimension (Cores) for AWS Marketplace
    Contract contract =
        givenContractCreatedViaMessageBroker(BillingProvider.AWS, Map.of(CORES, DEFAULT_CAPACITY));

    // Then: Verify contract was created with all expected fields
    var actual = service.getContracts(contract).getFirst();
    verifyCommonContractFields(contract, actual);
    verifyAwsBillingProviderId(contract, actual);

    // Verify metrics: Should have exactly 1 metric (Cores)
    assertEquals(1, actual.getMetrics().size(), "Should have exactly 1 metric (Cores)");
    verifyMetric(actual, contract.getProduct().getMetric(CORES), DEFAULT_CAPACITY);
  }

  @TestPlanName("contracts-creation-TC002")
  @Test
  void shouldProcessValidPurePaygContractWithoutDimensionsForAwsMarketplace() {
    // Given: A PURE PAYG contract (Sockets metric is invalid for ROSA, so filtered out)
    Contract contract =
        givenContractCreatedViaMessageBroker(
            BillingProvider.AWS, Map.of(SOCKETS, DEFAULT_CAPACITY));

    // Then: Verify contract was created with all expected fields
    var actual = service.getContracts(contract).getFirst();
    verifyCommonContractFields(contract, actual);
    verifyAwsBillingProviderId(contract, actual);

    // Verify metrics: Should have 0 metrics (pure PAYG, no valid prepaid dimensions)
    assertEquals(0, actual.getMetrics().size(), "Pure PAYG contract should have 0 metrics");
  }

  @TestPlanName("contracts-creation-TC003")
  @Test
  void shouldProcessValidPaygContractWithOneDimensionForAzureMarketplace() {
    // Given: A valid PAYG contract with one valid dimension (Cores) for Azure Marketplace
    Contract contract =
        givenContractCreatedViaMessageBroker(
            BillingProvider.AZURE, Map.of(CORES, DEFAULT_CAPACITY));

    // Then: Verify contract was created with all expected fields
    var actual = service.getContracts(contract).getFirst();
    verifyCommonContractFields(contract, actual);
    verifyAzureBillingProviderId(contract, actual);

    // Verify metrics: Should have exactly 1 metric (Cores)
    assertEquals(1, actual.getMetrics().size(), "Should have exactly 1 metric (Cores)");
    verifyMetric(actual, contract.getProduct().getMetric(CORES), DEFAULT_CAPACITY);
  }

  @TestPlanName("contracts-creation-TC004")
  @Test
  void shouldProcessValidPurePaygContractWithoutDimensionsForAzureMarketplace() {
    // Given: A PURE PAYG contract (Sockets metric is invalid for ROSA, so filtered out)
    Contract contract =
        givenContractCreatedViaMessageBroker(
            BillingProvider.AZURE, Map.of(SOCKETS, DEFAULT_CAPACITY));

    // Then: Verify contract was created with all expected fields
    var actual = service.getContracts(contract).getFirst();
    verifyCommonContractFields(contract, actual);
    verifyAzureBillingProviderId(contract, actual);

    // Verify metrics: Should have 0 metrics (pure PAYG, no valid prepaid dimensions)
    assertEquals(0, actual.getMetrics().size(), "Pure PAYG contract should have 0 metrics");
  }

  @TestPlanName("contracts-creation-TC005")
  @Test
  void shouldProcessContractWithMultipleValidMetrics() {
    // Given: A contract with multiple valid metrics/dimensions (Cores and Instance-hours)
    Contract contract =
        givenContractCreatedViaMessageBroker(
            BillingProvider.AWS,
            Map.of(CORES, DEFAULT_CAPACITY, INSTANCE_HOURS, INSTANCE_HOURS_CAPACITY));

    // Then: Verify contract was created with all expected fields
    var actual = service.getContracts(contract).getFirst();
    verifyCommonContractFields(contract, actual);
    verifyAwsBillingProviderId(contract, actual);

    // Verify metrics: Should have exactly 2 metrics (Cores and Instance-hours)
    assertEquals(
        2,
        actual.getMetrics().size(),
        "Contract should have 2 valid metrics (Cores and Instance-hours)");
    verifyMetric(actual, contract.getProduct().getMetric(CORES), DEFAULT_CAPACITY);
    verifyMetric(actual, contract.getProduct().getMetric(INSTANCE_HOURS), INSTANCE_HOURS_CAPACITY);
  }

  @TestPlanName("contracts-creation-TC006")
  @Test
  void shouldProcessContractWithMultipleMetricsIncludingInvalidOne() {
    // Given: A contract with multiple metrics where one is invalid (Cores is valid, Sockets is not)
    Contract contract =
        givenContractCreatedViaMessageBroker(
            BillingProvider.AWS, Map.of(CORES, DEFAULT_CAPACITY, SOCKETS, DEFAULT_CAPACITY));

    // Then: Verify contract was created with all expected fields
    var actual = service.getContracts(contract).getFirst();
    verifyCommonContractFields(contract, actual);
    verifyAwsBillingProviderId(contract, actual);

    // Verify metrics: Should have only 1 valid metric (Cores), invalid metric (Sockets) filtered
    // out
    assertEquals(
        1,
        actual.getMetrics().size(),
        "Contract should have only 1 valid metric (Cores), invalid metric (Sockets) filtered out");
    verifyMetric(actual, contract.getProduct().getMetric(CORES), DEFAULT_CAPACITY);
  }

  @TestPlanName("contracts-creation-TC007")
  @Test
  void shouldNotPersistContractWhenSubscriptionIsMissing() {
    // Given: A valid contract that we'll send with a missing subscription in search API
    // This simulates a scenario where required subscription data is not found
    Contract contract =
        buildRosaContract(orgId, BillingProvider.AWS, Map.of(CORES, DEFAULT_CAPACITY));
    wiremock.forProductAPI().stubOfferingData(contract.getOffering());
    wiremock.forPartnerAPI().stubPartnerSubscriptions(forContract(contract));
    // NOTE: Explicitly stub the search API to return empty array (no subscription found)
    wiremock.forSearchApi().stubSearchApiNotFound(contract.getSubscriptionNumber());

    Response sync = service.syncOffering(contract.getOffering().getSku());
    assertEquals(HttpStatus.SC_OK, sync.statusCode(), "Offering sync failed");

    // When: Publish message to Kafka topic without subscription data
    kafkaBridge.asOfPartnerGateway().send(contract);

    // Then: wait for the service to consume the message
    service.logs().assertContains("Error fetching subscription for contract");

    // And: Verify the contract was NOT created due to missing required subscription data
    // Wait for message to be processed - contract should NOT be created
    // Note: Using getContractsByOrgId since we expect no contracts to match contract details
    AwaitilityUtils.untilAsserted(() ->
        assertEquals(
            0,
            service.getContractsByOrgId(orgId).size(),
            "Contract should not be created when required subscription data is missing"));
  }

  @TestPlanName("contracts-creation-TC008")
  @Test
  void shouldFilterInvalidDimensionsForUnconfiguredSku() {
    // Given: A contract with an unconfigured SKU (no product tags) and invalid dimensions
    String unconfiguredSku = "UNCONFIGURED_" + orgId;
    Offering unconfiguredOffering = Offering.buildUnconfiguredOffering(unconfiguredSku);
    Contract contract =
        buildRosaContract(orgId, BillingProvider.AWS, Map.of(CORES, DEFAULT_CAPACITY)).toBuilder()
            .offering(unconfiguredOffering)
            .build();
    givenContractIsCreated(contract);

    // Then: Contract is created but all dimensions are filtered out for unconfigured SKU
    var contracts = service.getContractsByOrgId(orgId);
    assertEquals(1, contracts.size(), "Contract should be created");
    assertEquals(
        0,
        contracts.getFirst().getMetrics().size(),
        "All dimensions should be filtered out for unconfigured SKU");
  }

  private Contract givenContractCreatedViaMessageBroker(
      BillingProvider provider, Map<MetricId, Double> metrics) {
    Contract contract = buildRosaContract(orgId, provider, metrics);
    givenContractIsCreated(contract);
    return contract;
  }
}
