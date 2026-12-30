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
import static com.redhat.swatch.component.tests.utils.DateUtils.assertDatesAreEqual;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.AwaitilityUtils;
import com.redhat.swatch.component.tests.utils.RandomUtils;
import com.redhat.swatch.contract.test.model.SkuCapacityV2;
import com.redhat.swatch.contract.test.model.SubscriptionEventType;
import domain.BillingProvider;
import domain.Contract;
import domain.Offering;
import domain.Subscription;
import io.restassured.response.Response;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.Test;

public class ContractsTerminationComponentTest extends BaseContractComponentTest {

  private static final double ROSA_CORES_CAPACITY = 8.0;
  private static final double RHEL_CORES_CAPACITY = 4.0;
  private static final double RHEL_SOCKETS_CAPACITY = 1.0;

  @TestPlanName("contracts-termination-TC001")
  @Test
  void shouldRemainActiveAfterReceivingMessageWithFutureEndDate() {
    // Given: An active contract exists
    Contract initialContract = givenContractCreatedViaMessageBroker();

    // When: A UMB message is received with a future end date
    whenUpdateContractViaMessageBroker(initialContract);

    // Then: The existing contract should remain active
    var actual = thenContractIsUpdatedViaMessageBroker(initialContract);
    assertNotNull(actual.getEndDate());
    assertTrue(
        actual.getEndDate().isAfter(OffsetDateTime.now()),
        "End date should still be in the future (contract remains active)");
  }

  @TestPlanName("contracts-termination-TC002")
  @Test
  void shouldUpdateEndDateAfterReceivingMessageWithNewEndDate() {
    // Given: An active contract exists
    Contract initialContract = givenContractCreatedViaMessageBroker();

    // When: A UMB message is received with a new end date
    Contract updatedContract = whenUpdateContractViaMessageBroker(initialContract);

    // Then: The contract end date should be updated to the value from the message
    var actual = thenContractIsUpdatedViaMessageBroker(initialContract);
    assertNotNull(actual.getEndDate(), "End date should not be null");
    assertDatesAreEqual(updatedContract.getEndDate(), actual.getEndDate());
  }

  @TestPlanName("contracts-termination-TC003")
  @Test
  void shouldUpdateEndDateForExistingTerminatedContractAfterReceivingMessage() {
    // Given: A terminated contract exists (end date in the past)
    Contract terminatedContract = givenContractTerminatedViaMessageBroker();

    // When: A UMB message is received with a new end date
    Contract updatedContract = whenUpdateContractViaMessageBroker(terminatedContract);

    // Then: The contract end date should be updated to the value from the message
    var actual = thenContractIsUpdatedViaMessageBroker(updatedContract);
    assertDatesAreEqual(actual.getEndDate(), updatedContract.getEndDate());
  }

  @TestPlanName("contracts-termination-TC004")
  @Test
  void shouldCreateContractAfterReceivingMessageForNonExistingContract() {
    // Given: No contract exists

    // When: A UMB message is received for a non-existing contract
    Contract contract =
        Contract.buildRosaContract(orgId, BillingProvider.AWS, Map.of(CORES, ROSA_CORES_CAPACITY));
    wiremock.forProductAPI().stubOfferingData(contract.getOffering());
    wiremock.forSearchApi().stubGetSubscriptionBySubscriptionNumber(contract);
    service.syncOffering(contract.getOffering().getSku());
    whenUpdateContractViaMessageBroker(contract);

    // Wait for the contract to be processed
    AwaitilityUtils.until(() -> service.getContracts(contract).size(), size -> size == 1);

    // Then: The contract should be created with the end date from the message
    var actual = thenContractIsCreatedViaMessageBroker(contract);
    assertNotNull(actual.getEndDate(), "End date should not be null");
    assertTrue(
        actual.getEndDate().isAfter(OffsetDateTime.now()), "End date should be in the future");
  }

  @TestPlanName("contracts-termination-TC005")
  @Test
  void shouldReactivateTerminatedContractAfterReceivingMessageWithFutureEndDate() {
    // Given: A terminated contract exists (end date in the past)
    Contract terminatedContract = givenContractTerminatedViaMessageBroker();

    // When: A UMB message is received with a future end date
    Contract updatedContract = whenUpdateContractViaMessageBroker(terminatedContract);

    // Then: The contract should be reactivated with the future end date
    var actual = thenContractIsUpdatedViaMessageBroker(updatedContract);
    assertNotNull(actual.getEndDate(), "End date should not be null");
    assertDatesAreEqual(updatedContract.getEndDate(), actual.getEndDate());
  }

  @TestPlanName("contracts-termination-TC006")
  @Test
  void shouldDecreaseCapacityWhenContractIsTerminated() {
    // Given: An active ROSA contract exists with capacity
    Contract contract = givenContractCreatedViaMessageBroker();
    int initialCapacity = givenCapacityIsIncreased(contract);

    // When: A Partner Gateway message sets the contract end date in the past
    whenUpdateContractViaMessageBroker(contract, OffsetDateTime.now().minusMinutes(30));

    // Then: The capacity decreases to zero
    int newCapacity = thenCapacityIsDecreased(contract, initialCapacity);
    assertTrue(newCapacity < initialCapacity, "Capacity should have decreased");
    assertEquals(0, newCapacity, "Capacity should be 0");
  }

  @TestPlanName("contracts-termination-TC007")
  @Test
  void shouldUpdateSubscriptionTableWhenEndDateChanges() {
    // Given: An active subscription exists for a RHEL product
    var subscription = givenRhelSubscriptionIsActiveInCapacityReport();

    // When: The subscription is updated with an end date of tomorrow at 23:59:59
    OffsetDateTime terminationDate =
        OffsetDateTime.now().plusDays(1).withHour(23).withMinute(59).withSecond(59).withNano(0);
    Subscription updatedSubscription = subscription.toBuilder().endDate(terminationDate).build();
    assertEquals(
        HttpStatus.SC_OK,
        service.saveSubscriptions(true, updatedSubscription).statusCode(),
        "Updating subscription should succeed");

    // Then: The subscription table is updated with next_event_date and next_event_type
    thenSubscriptionIsUpdatedWithNextEventData(subscription, terminationDate);
  }

  private Contract givenContractTerminatedViaMessageBroker() {
    Contract contract =
        Contract.buildRosaContract(orgId, BillingProvider.AWS, Map.of(CORES, ROSA_CORES_CAPACITY))
            // end date in the past
            .toBuilder()
            .endDate(OffsetDateTime.now().minusDays(1))
            .build();
    return whenSendContractViaMessageBroker(contract);
  }

  private Contract givenContractCreatedViaMessageBroker() {
    Contract contract =
        Contract.buildRosaContract(orgId, BillingProvider.AWS, Map.of(CORES, ROSA_CORES_CAPACITY));
    return whenSendContractViaMessageBroker(contract);
  }

  private Subscription givenRhelSubscriptionIsActiveInCapacityReport() {
    String sku = RandomUtils.generateRandom();

    // mock offering data
    wiremock
        .forProductAPI()
        .stubOfferingData(
            Offering.buildRhelOffering(sku, RHEL_CORES_CAPACITY, RHEL_SOCKETS_CAPACITY));
    assertEquals(
        HttpStatus.SC_OK, service.syncOffering(sku).statusCode(), "Sync offering should succeed");

    // build RHEL subscription
    Subscription sub = Subscription.buildRhelSubscriptionUsingSku(orgId, Map.of(), sku);
    assertEquals(
        HttpStatus.SC_OK,
        service.saveSubscriptions(true, sub).statusCode(),
        "Building a Rhel subscription should succeed");

    // get initial capacity
    Optional<SkuCapacityV2> skuItem =
        service.getSkuCapacityByProductIdForOrgAndSku(
            sub.getProduct(), sub.getOrgId(), sub.getOffering().getSku());
    assertTrue(skuItem.isPresent(), "SKU item should be present");

    var containsNumber =
        skuItem.stream()
            .filter(i -> i.getSubscriptions() != null)
            .flatMap(i -> i.getSubscriptions().stream())
            .anyMatch(s -> sub.getSubscriptionNumber().equals(s.getNumber()));
    assertTrue(containsNumber, "Active subscriptions should include created subscription number");
    return sub;
  }

  private Contract whenUpdateContractViaMessageBroker(Contract initialContract) {
    return whenUpdateContractViaMessageBroker(initialContract, OffsetDateTime.now().plusDays(30));
  }

  private Contract whenUpdateContractViaMessageBroker(
      Contract initialContract, OffsetDateTime endDate) {
    Contract updatedContract = initialContract.toBuilder().endDate(endDate).build();
    wiremock.forPartnerAPI().stubPartnerSubscriptions(forContract(updatedContract));
    kafkaBridge.asOfPartnerGateway().send(updatedContract);
    return updatedContract;
  }

  private Contract whenSendContractViaMessageBroker(Contract contract) {
    wiremock.forProductAPI().stubOfferingData(contract.getOffering());
    wiremock.forPartnerAPI().stubPartnerSubscriptions(forContract(contract));
    wiremock.forSearchApi().stubGetSubscriptionBySubscriptionNumber(contract);

    Response sync = service.syncOffering(contract.getOffering().getSku());
    assertEquals(HttpStatus.SC_OK, sync.statusCode(), "Sync offering should succeed");

    // Send the contract via Message Broker
    kafkaBridge.asOfPartnerGateway().send(contract);

    // Wait for the contract to be processed
    AwaitilityUtils.until(() -> service.getContracts(contract).size(), size -> size == 1);
    return contract;
  }

  private com.redhat.swatch.contract.test.model.Contract thenContractIsUpdatedViaMessageBroker(
      Contract initialContract) {
    return thenContractIsUpdatedWithMessageViaMessageBroker(
        initialContract, "Existing contracts and subscriptions updated");
  }

  private com.redhat.swatch.contract.test.model.Contract thenContractIsCreatedViaMessageBroker(
      Contract initialContract) {
    return thenContractIsUpdatedWithMessageViaMessageBroker(
        initialContract, "New contract created");
  }

  private com.redhat.swatch.contract.test.model.Contract
      thenContractIsUpdatedWithMessageViaMessageBroker(
          Contract initialContract, String expectedMessage) {
    service.logs().assertContains(expectedMessage);
    var contracts = service.getContracts(initialContract);
    assertEquals(1, contracts.size());
    return contracts.getFirst();
  }

  private void thenSubscriptionIsUpdatedWithNextEventData(
      Subscription subscription, OffsetDateTime expectedNextEventDate) {
    var skuItem =
        AwaitilityUtils.until(
            () ->
                service.getSkuCapacityByProductIdForOrgAndSku(
                    subscription.getProduct(),
                    subscription.getOrgId(),
                    subscription.getOffering().getSku()),
            item ->
                item.isPresent()
                    && item.get().getNextEventType() != null
                    && item.get().getNextEventDate() != null);

    assertTrue(skuItem.isPresent(), "SKU item should be present");
    assertEquals(
        SubscriptionEventType.SUBSCRIPTION_END,
        skuItem.get().getNextEventType(),
        "next_event_type should be 'Subscription End'");
    assertDatesAreEqual(expectedNextEventDate, skuItem.get().getNextEventDate());
  }
}
