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
package com.redhat.swatch.contract.repository;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.redhat.swatch.common.model.ServiceLevel;
import com.redhat.swatch.common.model.Usage;
import com.redhat.swatch.configuration.registry.MetricId;
import io.quarkus.panache.common.Sort;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.candlepin.clock.ApplicationClock;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class SubscriptionRepositoryTest {

  private static final String BILLING_ACCOUNT_ID = "sellerAcctId";
  private static final String PRODUCT_TAG = "rosa";
  private static final String CORES = "Cores";
  private static final OffsetDateTime START =
      OffsetDateTime.of(2021, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
  private static final OffsetDateTime END =
      OffsetDateTime.of(2022, 2, 2, 0, 0, 0, 0, ZoneOffset.UTC);

  private OffsetDateTime now;
  private final SubscriptionMeasurementKey physicalCores =
      createMeasurementKey("PHYSICAL", MetricId.fromString(CORES));

  @Inject SubscriptionRepository subscriptionRepo;
  @Inject OfferingRepository offeringRepo;
  @Inject SubscriptionCapacityViewRepository subscriptionCapacityViewRepo;
  @Inject ContractRepository contractRepo;
  @Inject ApplicationClock clock;

  @BeforeEach
  void setup() {
    now = clock.now();
  }

  SubscriptionMeasurementKey createMeasurementKey(String type, MetricId metric) {
    var key = new SubscriptionMeasurementKey();
    key.setMeasurementType(type);
    key.setMetricId(metric.toString());
    return key;
  }

  @TestTransaction
  @Test
  void testFiltersByOrgId() {
    var wrongOrgId = createSubscription("wrong");
    var correctOrgId = createSubscription("org123");

    wrongOrgId.setSubscriptionNumber("sub123");
    wrongOrgId.getSubscriptionMeasurements().put(physicalCores, 1.0);

    correctOrgId.setSubscriptionNumber("sub123");
    correctOrgId.getSubscriptionMeasurements().put(physicalCores, 42.0);

    subscriptionRepo.persist(wrongOrgId);
    subscriptionRepo.persistAndFlush(correctOrgId);

    var criteria =
        DbReportCriteria.builder()
            .orgId("org123")
            .beginning(OffsetDateTime.now().minusYears(2))
            .ending(OffsetDateTime.now().plusYears(2))
            .build();

    var result = subscriptionRepo.findByCriteria(criteria).stream().findFirst();

    result.ifPresentOrElse(
        x -> {
          assertEquals(42.0, x.getSubscriptionMeasurements().get(physicalCores), 42.0);
          assertEquals(1, x.getSubscriptionMeasurements().size());
        },
        () -> fail("No matching subscription"));
  }

  @TestTransaction
  @Test
  void testFiltersOutSubsBeforeRange() {
    subscriptionRepo.persistAndFlush(createSubscription("org123"));

    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder().beginning(END.plusDays(1)).ending(END.plusDays(5)).build());
    assertTrue(result.isEmpty());
  }

  @TestTransaction
  @Test
  void testFiltersOutSubsAfterRange() {
    subscriptionRepo.persistAndFlush(createSubscription("org123"));

    var future = OffsetDateTime.now().plusYears(100);
    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .beginning(future.plusDays(1))
                .ending(future.plusDays(5))
                .build());
    assertTrue(result.isEmpty());
  }

  @TestTransaction
  @Test
  void testFindsSubStartingBeforeRangeAndEndingDuringRange() {
    var subscription = createStandardStartAndEndSuscription();

    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .beginning(START.plusDays(5))
                .ending(END.plusDays(5))
                .build());
    assertThat(result, contains(subscription));
  }

  @TestTransaction
  @Test
  void testFindsSubStartingBeforeRangeAndEndingAfterRange() {
    var subscription = createStandardStartAndEndSuscription();

    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .beginning(START.plusDays(5))
                .ending(END.minusDays(5))
                .build());
    assertThat(result, contains(subscription));
  }

  @TestTransaction
  @Test
  void testFindsSubStartingDuringRangeAndEndingDuringRange() {
    var subscription = createStandardStartAndEndSuscription();

    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .beginning(START.minusDays(5))
                .ending(END.plusDays(5))
                .build());
    assertThat(result, contains(subscription));
  }

  @TestTransaction
  @Test
  void testFindsSubStartingDuringRangeAndEndingAfterRange() {
    var subscription = createStandardStartAndEndSuscription();

    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .beginning(START.minusDays(5))
                .ending(END.minusDays(5))
                .build());
    assertThat(result, contains(subscription));
  }

  private SubscriptionEntity createStandardStartAndEndSuscription() {
    SubscriptionEntity subscription = createSubscription("org123");
    subscription.setStartDate(START);
    subscription.setEndDate(END);
    subscriptionRepo.persistAndFlush(subscription);
    return subscription;
  }

  @TestTransaction
  @Test
  void testMetricsCriteriaForPhysical() {
    var subscription = createStandardStartAndEndSuscription();
    subscription.getSubscriptionMeasurements().put(physicalCores, 42.0);
    subscriptionRepo.persistAndFlush(subscription);

    var hypervisorSub = createStandardStartAndEndSuscription();
    hypervisorSub.setOrgId("abc");
    var hypervisorCores = createMeasurementKey("HYPERVISOR", MetricId.fromString(CORES));
    hypervisorSub.getSubscriptionMeasurements().put(hypervisorCores, 3.0);

    subscriptionRepo.persistAndFlush(hypervisorSub);
    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .hypervisorReportCategory(HypervisorReportCategory.NON_HYPERVISOR)
                .metricId(CORES)
                .build());
    assertThat(result, not(contains(hypervisorSub)));
    assertThat(result, contains(subscription));
  }

  @TestTransaction
  @Test
  void testMetricsCriteriaForHypervisor() {
    var subscription = createStandardStartAndEndSuscription();
    subscription.getSubscriptionMeasurements().put(physicalCores, 42.0);
    subscriptionRepo.persistAndFlush(subscription);

    var hypervisorSub = createStandardStartAndEndSuscription();
    hypervisorSub.setOrgId("abc");
    hypervisorSub.getSubscriptionMeasurements().clear();
    var hypervisorCores = createMeasurementKey("HYPERVISOR", MetricId.fromString(CORES));
    hypervisorSub.getSubscriptionMeasurements().put(hypervisorCores, 3.0);
    subscriptionRepo.persistAndFlush(hypervisorSub);

    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .hypervisorReportCategory(HypervisorReportCategory.HYPERVISOR)
                .metricId(CORES)
                .build());
    assertThat(result, contains(hypervisorSub));
    assertThat(result, not(contains(subscription)));
  }

  @TestTransaction
  @Test
  void findsAllSubscriptionsForAGivenSku() {
    OfferingEntity mct3718 = createOffering("MCT3718", 1066);
    OfferingEntity rh00798 = createOffering("RH00798", 1512);
    offeringRepo.persist(List.of(mct3718, rh00798));
    offeringRepo.flush();

    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription1 = createSubscription("1");
      subscription1.setOffering(mct3718);

      SubscriptionEntity subscription2 = createSubscription("1");
      subscription2.setOffering(rh00798);

      SubscriptionEntity subscription3 = createSubscription("2");
      subscription3.setOffering(mct3718);
      subscriptionRepo.persist(List.of(subscription1, subscription2, subscription3));
    }

    var result = subscriptionRepo.findByOfferingSku("MCT3718", 0, 5);
    assertEquals(5, result.size());

    result = subscriptionRepo.findByOfferingSku("MCT3718", 0, 1000);
    assertEquals(10, result.size());
  }

  @TestTransaction
  @Test
  void canInsertAndRetrieveSubscriptions() {
    // Because the findActiveSubscription query uses CURRENT_TIMESTAMP,
    // reset NOW so that it is current and not fixed.
    now = OffsetDateTime.now();
    SubscriptionEntity subscription = createSubscription("1", "123", "sellerAcctId");
    OfferingEntity offering = createOffering("testSku", "rosa", 1066, null, null, null);
    subscription.setOffering(offering);
    offeringRepo.persist(offering);
    subscriptionRepo.persistAndFlush(subscription);

    SubscriptionEntity retrieved =
        subscriptionRepo.findActiveSubscription(subscription.getSubscriptionNumber()).stream()
            .findFirst()
            .orElse(null);

    // because of an issue with precision related to findActiveSubscription passing the entity
    // cache, we'll have to check fields
    assertEquals(subscription.getSubscriptionNumber(), retrieved.getSubscriptionNumber());
    assertEquals(subscription.getOffering().getSku(), retrieved.getOffering().getSku());
    assertEquals(subscription.getOrgId(), retrieved.getOrgId());
    assertEquals(subscription.getQuantity(), retrieved.getQuantity());
    assertTrue(
        Duration.between(subscription.getStartDate(), retrieved.getStartDate()).abs().getSeconds()
            < 1L);
    assertTrue(
        Duration.between(subscription.getEndDate(), retrieved.getEndDate()).abs().getSeconds()
            < 1L);
  }

  @TestTransaction
  @Test
  void canMatchOfferings() {
    SubscriptionEntity subscription = createSubscription("1", "123", "sellerAcctId");
    OfferingEntity o1 =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    subscription.setOffering(o1);
    offeringRepo.persist(o1);
    subscriptionRepo.persist(subscription);

    OfferingEntity o2 =
        createOffering("testSku2", "rosa", 1, ServiceLevel.PREMIUM, Usage.PRODUCTION, "ocp");
    offeringRepo.persistAndFlush(o2);

    String productTag = "rosa";
    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .productTag(productTag)
                .serviceLevel(ServiceLevel.STANDARD)
                .usage(Usage.PRODUCTION)
                .billingProvider(BillingProvider._ANY)
                .billingAccountId("sellerAcctId")
                .beginning(now)
                .ending(now)
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());
    assertEquals(1, resultList.size());

    var result = resultList.get(0);
    assertEquals("testSku1", result.getOffering().getSku());
  }

  @TestTransaction
  @Test
  void resolvesMissingOfferingSlaAndUsageWhenFilteringByDefaults() {
    List<OfferingEntity> offerings =
        List.of(
            createOffering("missing-both", PRODUCT_TAG, 1066, null, null, "ocp"),
            createOffering(
                "unmapped-both", PRODUCT_TAG, 1066, ServiceLevel.EMPTY, Usage.EMPTY, "ocp"),
            createOffering("missing-sla", PRODUCT_TAG, 1066, null, Usage.PRODUCTION, "ocp"),
            createOffering("missing-usage", PRODUCT_TAG, 1066, ServiceLevel.PREMIUM, null, "ocp"),
            createOffering(
                "explicit-defaults",
                PRODUCT_TAG,
                1066,
                ServiceLevel.PREMIUM,
                Usage.PRODUCTION,
                "ocp"),
            createOffering(
                "other-values",
                PRODUCT_TAG,
                1066,
                ServiceLevel.STANDARD,
                Usage.DEVELOPMENT_TEST,
                "ocp"));
    offeringRepo.persist(offerings);
    offeringRepo.flush();

    List<String> subscriptionNumbers =
        List.of(
            "sub-missing-both",
            "sub-unmapped-both",
            "sub-missing-sla",
            "sub-missing-usage",
            "sub-explicit-defaults",
            "sub-other-values");
    for (int i = 0; i < offerings.size(); i++) {
      SubscriptionEntity subscription =
          createSubscription(
              "org-sla-usage-defaults", subscriptionNumbers.get(i), BILLING_ACCOUNT_ID);
      subscription.setOffering(offerings.get(i));
      subscriptionRepo.persist(subscription);
    }
    subscriptionRepo.flush();

    var criteria =
        DbReportCriteria.builder()
            .orgId("org-sla-usage-defaults")
            .productTag(PRODUCT_TAG)
            .serviceLevel(ServiceLevel.PREMIUM)
            .usage(Usage.PRODUCTION)
            .beginning(now)
            .ending(now)
            .resolvedSlaUsageFiltering(true)
            .build();

    var result = subscriptionRepo.findByCriteria(criteria);

    assertEquals(
        Set.of("sub-missing-both", "sub-missing-sla", "sub-missing-usage", "sub-explicit-defaults"),
        result.stream().map(SubscriptionEntity::getSubscriptionNumber).collect(Collectors.toSet()));

    var resolvedCapacityViewCriteria =
        SubscriptionCapacityViewRepository.buildSearchSpecification(
            "org-sla-usage-defaults",
            null,
            null,
            ServiceLevel.PREMIUM,
            Usage.PRODUCTION,
            null,
            null,
            null,
            true);
    var resolvedCapacityViewResult =
        subscriptionCapacityViewRepo.streamBy(resolvedCapacityViewCriteria).toList();
    assertEquals(
        Set.of("sub-missing-both", "sub-missing-sla", "sub-missing-usage", "sub-explicit-defaults"),
        resolvedCapacityViewResult.stream()
            .map(SubscriptionCapacityView::getSubscriptionNumber)
            .collect(Collectors.toSet()));

    var unmappedCriteria =
        criteria.toBuilder().serviceLevel(ServiceLevel.EMPTY).usage(Usage.EMPTY).build();
    var unmappedResult = subscriptionRepo.findByCriteria(unmappedCriteria);
    assertEquals(
        Set.of("sub-unmapped-both"),
        unmappedResult.stream()
            .map(SubscriptionEntity::getSubscriptionNumber)
            .collect(Collectors.toSet()));

    var unmappedCapacityViewCriteria =
        SubscriptionCapacityViewRepository.buildSearchSpecification(
            "org-sla-usage-defaults",
            null,
            null,
            ServiceLevel.EMPTY,
            Usage.EMPTY,
            null,
            null,
            null,
            true);
    var unmappedCapacityViewResult =
        subscriptionCapacityViewRepo.streamBy(unmappedCapacityViewCriteria).toList();
    assertEquals(
        Set.of("sub-unmapped-both"),
        unmappedCapacityViewResult.stream()
            .map(SubscriptionCapacityView::getSubscriptionNumber)
            .collect(Collectors.toSet()));

    var legacyResult =
        subscriptionRepo.findByCriteria(
            criteria.toBuilder().resolvedSlaUsageFiltering(false).build());
    assertEquals(
        Set.of("sub-explicit-defaults"),
        legacyResult.stream()
            .map(SubscriptionEntity::getSubscriptionNumber)
            .collect(Collectors.toSet()));

    var legacyEmptyCriteria =
        criteria.toBuilder()
            .serviceLevel(ServiceLevel.EMPTY)
            .usage(Usage.EMPTY)
            .resolvedSlaUsageFiltering(false)
            .build();
    var legacyEmptyResult = subscriptionRepo.findByCriteria(legacyEmptyCriteria);
    assertEquals(
        Set.of("sub-missing-both", "sub-unmapped-both"),
        legacyEmptyResult.stream()
            .map(SubscriptionEntity::getSubscriptionNumber)
            .collect(Collectors.toSet()));

    var legacyEmptyCapacityViewCriteria =
        SubscriptionCapacityViewRepository.buildSearchSpecification(
            "org-sla-usage-defaults",
            null,
            null,
            ServiceLevel.EMPTY,
            Usage.EMPTY,
            null,
            null,
            null,
            false);
    var legacyEmptyCapacityViewResult =
        subscriptionCapacityViewRepo.streamBy(legacyEmptyCapacityViewCriteria).toList();
    assertEquals(
        Set.of("sub-missing-both", "sub-unmapped-both"),
        legacyEmptyCapacityViewResult.stream()
            .map(SubscriptionCapacityView::getSubscriptionNumber)
            .collect(Collectors.toSet()));
  }

  @TestTransaction
  @Test
  void filtersByLicenseIdViaContract() {
    OfferingEntity offering = persistRosaOffering("licenseSku");
    var matching = persistAwsSubscriptionWithContractLicense(offering, "subA", "license-a");
    persistAwsSubscriptionWithContractLicense(offering, "subB", "license-b");

    var results = findByLicenseId("license-a", false);

    assertEquals(1, results.size());
    assertEquals(matching.getSubscriptionNumber(), results.get(0).getSubscriptionNumber());
  }

  @TestTransaction
  @Test
  void licenseIdFilterDoesNotMatchNullLicenseOnContract() {
    OfferingEntity offering = persistRosaOffering("nullLicenseSku");
    persistAwsSubscriptionWithContractLicense(offering, "subNull", null);

    assertTrue(findByLicenseId("missing-license", false).isEmpty());
  }

  @TestTransaction
  @Test
  void licenseIdFilterRequiresMatchingStartDate() {
    OfferingEntity offering = persistRosaOffering("startDateSku");
    SubscriptionEntity subscription = createSubscription("org123", "subStart", BILLING_ACCOUNT_ID);
    subscription.setOffering(offering);
    subscription.setBillingProvider(BillingProvider.AWS);
    subscriptionRepo.persist(subscription);
    contractRepo.persistAndFlush(
        ContractEntity.builder()
            .uuid(UUID.randomUUID())
            .orgId(subscription.getOrgId())
            .subscriptionNumber(subscription.getSubscriptionNumber())
            .startDate(subscription.getStartDate().minusDays(1))
            .endDate(subscription.getEndDate())
            .lastUpdated(now)
            .offering(offering)
            .billingProvider("aws")
            .billingAccountId(BILLING_ACCOUNT_ID)
            .vendorProductCode("product-code")
            .licenseId("license-start")
            .build());

    assertTrue(findByLicenseId("license-start", false).isEmpty());
  }

  @TestTransaction
  @Test
  void filtersByLicenseIdOnSubscriptionWhenEnabled() {
    OfferingEntity offering = persistRosaOffering("subLicenseSku");
    var matching = persistAwsSubscriptionWithSubscriptionLicense(offering, "subA", "license-a");
    persistAwsSubscriptionWithSubscriptionLicense(offering, "subB", "license-b");

    var results = findByLicenseId("license-a", true);

    assertEquals(1, results.size());
    assertEquals(matching.getSubscriptionNumber(), results.get(0).getSubscriptionNumber());
  }

  @TestTransaction
  @Test
  void licenseIdOnSubscriptionDoesNotMatchNullWhenEnabled() {
    OfferingEntity offering = persistRosaOffering("nullSubLicenseSku");
    persistAwsSubscriptionWithSubscriptionLicense(offering, "subNull", null);

    assertTrue(findByLicenseId("missing-license", true).isEmpty());
  }

  @TestTransaction
  @Test
  void licenseIdFilterUsesOnlySourceSelectedByFlag() {
    OfferingEntity offering = persistRosaOffering("mixedLicenseSku");
    var subscription = persistAwsSubscriptionWithContractLicense(offering, "subMixed", "license-b");
    subscription.setLicenseId("license-a");
    subscriptionRepo.persistAndFlush(subscription);

    var bySubscriptionLicense = findByLicenseId("license-a", true);
    assertEquals(1, bySubscriptionLicense.size());
    assertEquals(
        subscription.getSubscriptionNumber(), bySubscriptionLicense.get(0).getSubscriptionNumber());
    assertTrue(findByLicenseId("license-b", true).isEmpty());

    var byContractLicense = findByLicenseId("license-b", false);
    assertEquals(1, byContractLicense.size());
    assertEquals(
        subscription.getSubscriptionNumber(), byContractLicense.get(0).getSubscriptionNumber());
    assertTrue(findByLicenseId("license-a", false).isEmpty());
  }

  @TestTransaction
  @Test
  void doesNotMatchMismatchedSkusOfferings() {
    OfferingEntity offering = createOffering("testSku", "rosa", 1066, null, null, null);
    offeringRepo.persist(offering);

    SubscriptionEntity subscription = createSubscription("1", "123", "sellerAcctId");
    subscription.setOffering(offering);
    subscriptionRepo.persistAndFlush(subscription);

    OfferingEntity o1 =
        createOffering("otherSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persistAndFlush(o1);
    OfferingEntity o2 =
        createOffering("otherSku2", "rosa", 1, ServiceLevel.PREMIUM, Usage.PRODUCTION, "ocp");
    offeringRepo.persistAndFlush(o2);

    String productTag = "rosa";
    var result =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .productTag(productTag)
                .serviceLevel(ServiceLevel.STANDARD)
                .usage(Usage.PRODUCTION)
                .billingProvider(BillingProvider._ANY)
                .billingAccountId("sellerAcctId")
                .beginning(now)
                .ending(now)
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());
    assertEquals(0, result.size());
  }

  @TestTransaction
  @Test
  void doesNotMatchMismatchedBillingAccountId() {
    OfferingEntity offering = createOffering("testSku", "rosa", 1066, null, null, null);
    offeringRepo.persist(offering);

    SubscriptionEntity subscription = createSubscription("1", "123", "sellerAcctId");
    subscription.setOffering(offering);
    subscriptionRepo.persistAndFlush(subscription);

    OfferingEntity o1 =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(o1);
    OfferingEntity o2 =
        createOffering("testSku2", "rosa", 1, ServiceLevel.PREMIUM, Usage.PRODUCTION, "ocp");
    offeringRepo.persistAndFlush(o2);

    String productTag = "rosa";
    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .productTag(productTag)
                .serviceLevel(ServiceLevel.STANDARD)
                .usage(Usage.PRODUCTION)
                .billingProvider(BillingProvider._ANY)
                .billingAccountId("wrongSellerAccount")
                .beginning(now)
                .ending(now)
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());

    assertEquals(0, resultList.size());
  }

  @TestTransaction
  @Test
  void removeAllButMostRecentMarketplaceSubscriptions() {
    SubscriptionEntity subscription1 =
        createSubscription("1", "123", "sellerAcctId", now.minusDays(30), now.plusDays(10));
    SubscriptionEntity subscription2 =
        createSubscription("1", "234", "sellerAcctId", now.minusHours(1), now.plusDays(30));
    OfferingEntity offering =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    List<SubscriptionEntity> subscriptions = List.of(subscription1, subscription2);
    subscriptions.forEach(x -> x.setOffering(offering));
    offeringRepo.persist(offering);
    subscriptions.forEach(subscriptionRepo::persistAndFlush);

    String productTag = "rosa";

    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .productTag(productTag)
                .serviceLevel(ServiceLevel.STANDARD)
                .usage(Usage.PRODUCTION)
                .billingProvider(BillingProvider._ANY)
                .billingAccountId("sellerAcctId")
                .beginning(now)
                .ending(now)
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());

    assertEquals(2, resultList.size());

    var result1 = resultList.get(0);
    var result2 = resultList.get(1);

    assertTrue(result1.getStartDate().isAfter(result2.getStartDate()));
  }

  @TestTransaction
  @Test
  void findsAllSubscriptionsForUsage() {
    OfferingEntity mct3718 =
        createOffering(
            "MCT3718", "rosa", 1066, ServiceLevel.SELF_SUPPORT, Usage.PRODUCTION, "ROLE");
    offeringRepo.persist(mct3718);

    OfferingEntity mctNonProd =
        createOffering(
            "MCTNONPROD", "rosa", 1776, ServiceLevel.SELF_SUPPORT, Usage.DISASTER_RECOVERY, "ROLE");
    offeringRepo.persist(mctNonProd);

    for (int i = 0; i < 5; i++) {
      SubscriptionEntity s1 =
          createSubscription("1", String.valueOf(new Random().nextInt()), "sellerAcctId");
      s1.setOffering(mct3718);
      subscriptionRepo.persistAndFlush(s1);

      SubscriptionEntity s2 =
          createSubscription("1", String.valueOf(new Random().nextInt()), "sellerAcctId");
      s2.setOffering(mctNonProd);
      subscriptionRepo.persistAndFlush(s2);
    }
    var criteria = DbReportCriteria.builder().usage(Usage.PRODUCTION).build();

    var result = subscriptionRepo.findByCriteria(criteria);
    assertEquals(5, result.size());
  }

  @TestTransaction
  @Test
  void findsAllSubscriptionsForSla() {
    OfferingEntity mct3718 =
        createOffering(
            "MCT3718", "rosa", 1066, ServiceLevel.SELF_SUPPORT, Usage.PRODUCTION, "ROLE");
    offeringRepo.persist(mct3718);

    OfferingEntity mctPremium =
        createOffering(
            "MCTPREMIUM", "rosa", 1776, ServiceLevel.PREMIUM, Usage.DISASTER_RECOVERY, "ROLE");
    offeringRepo.persist(mctPremium);

    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription =
          createSubscription("1", String.valueOf(new Random().nextInt()), "sellerAcctId");
      subscription.setOffering(mct3718);
      subscriptionRepo.persistAndFlush(subscription);

      subscription =
          createSubscription("1", String.valueOf(new Random().nextInt()), "sellerAcctId");
      subscription.setOffering(mctPremium);
      subscriptionRepo.persistAndFlush(subscription);
    }
    var criteria = DbReportCriteria.builder().serviceLevel(ServiceLevel.SELF_SUPPORT).build();

    var result = subscriptionRepo.findByCriteria(criteria);
    assertEquals(5, result.size());
  }

  @TestTransaction
  @Test
  void findsUnlimitedSubscriptions() {
    var s1 = createSubscription("org123", "sub123", "seller123");
    var s2 = createSubscription("org123", "sub321", "seller123");
    var offering1 = createOffering("testSkuUnlimited", "rosa", 1066, null, null, null);
    offering1.setHasUnlimitedUsage(true);
    List.of(s1, s2).forEach(x -> x.setOffering(offering1));

    var s3 = createSubscription("org123", "sub456", "seller123");
    var s4 = createSubscription("org123", "sub678", "seller123");
    var offering2 = createOffering("testSkuLimited", "rosa", 1066, null, null, null);
    offering2.setHasUnlimitedUsage(false);
    List.of(s3, s4).forEach(x -> x.setOffering(offering2));

    offeringRepo.persist(offering1);
    offeringRepo.persist(offering2);
    List.of(s1, s2, s3, s4).forEach(subscriptionRepo::persistAndFlush);

    var criteria = DbReportCriteria.builder().orgId("org123").build();
    var result = subscriptionRepo.findUnlimited(criteria);
    assertThat(result, Matchers.containsInAnyOrder(s1, s2));
  }

  @TestTransaction
  @Test
  void findsUnlimitedSubscriptionsEvenWhenMetricIdIsSpecified() {
    // Unlimited subscriptions don't have measurements (they're unlimited!), so when
    // metricId is specified in the criteria, we must not filter them out due to the
    // inner join on subscription_measurements.
    var unlimitedSub = createSubscription("org123", "unlimited123", "seller123");
    var unlimitedOffering = createOffering("unlimitedSku", "rosa", 1066, null, null, null);
    unlimitedOffering.setHasUnlimitedUsage(true);
    unlimitedSub.setOffering(unlimitedOffering);
    // Note: unlimited subscription has NO measurements

    var limitedSub = createSubscription("org123", "limited456", "seller123");
    var limitedOffering = createOffering("limitedSku", "rosa", 1066, null, null, null);
    limitedOffering.setHasUnlimitedUsage(false);
    limitedSub.setOffering(limitedOffering);
    limitedSub.addSubscriptionMeasurement("Cores", "PHYSICAL", 10.0);

    offeringRepo.persist(unlimitedOffering);
    offeringRepo.persist(limitedOffering);
    subscriptionRepo.persistAndFlush(unlimitedSub);
    subscriptionRepo.persistAndFlush(limitedSub);

    // When metricId is specified, unlimited subscriptions should still be found
    var criteriaWithMetricId =
        DbReportCriteria.builder()
            .orgId("org123")
            .metricId("Cores")
            .hypervisorReportCategory(HypervisorReportCategory.NON_HYPERVISOR)
            .build();
    var result = subscriptionRepo.findUnlimited(criteriaWithMetricId);

    // The unlimited subscription should be found even though it has no measurements
    assertThat(result, Matchers.containsInAnyOrder(unlimitedSub));
  }

  @TestTransaction
  @Test
  void testSubscriptionIsActive() {
    // Because the findActiveSubscription query uses CURRENT_TIMESTAMP,
    // reset NOW so that it is current and not fixed.
    now = OffsetDateTime.now();

    var s1 = createSubscription("org123", "sub123", "seller123");
    var s2 = createSubscription("org123", "sub321", "seller123");
    s2.setEndDate(null);

    var offering1 = createOffering("testSkuUnlimited", "rosa", 1066, null, null, null);
    List.of(s1, s2).forEach(x -> x.setOffering(offering1));

    offeringRepo.persist(offering1);
    List.of(s1, s2).forEach(subscriptionRepo::persistAndFlush);

    assertFalse(subscriptionRepo.findActiveSubscription(s1.getSubscriptionNumber()).isEmpty());
    assertFalse(subscriptionRepo.findActiveSubscription(s2.getSubscriptionNumber()).isEmpty());
  }

  @TestTransaction
  @Test
  void testFindBySpecificationWhenSubscriptionEndDateIsNull() {
    var s1 = createSubscription("org123", "sub123", "seller123");

    var s2 = createSubscription("org123", "sub321", "seller123");
    s2.setEndDate(null);

    var offering1 = createOffering("testSkuUnlimited", "rosa", 1066, null, null, null);
    List.of(s1, s2).forEach(x -> x.setOffering(offering1));

    offeringRepo.persist(offering1);
    List.of(s1, s2).forEach(subscriptionRepo::persistAndFlush);

    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now)
                .ending(now.plusDays(1))
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());
    assertEquals(2, resultList.size());
    assertTrue(resultList.contains(s2));
    assertTrue(resultList.contains(s1));
    assertThat(resultList, Matchers.containsInAnyOrder(s1, s2));
  }

  @TestTransaction
  @Test
  void testFilterByMostRecentSubscription() {
    var old = createSubscription("org123", "sub123", "seller123");
    old.setStartDate(now.minusDays(10).truncatedTo(ChronoUnit.SECONDS));

    var recent = createSubscription("org123", "sub123", "seller123");
    recent.setStartDate(now.truncatedTo(ChronoUnit.SECONDS));

    var offering =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(offering);

    List.of(old, recent)
        .forEach(x -> {
          x.setOffering(offering);
          subscriptionRepo.persistAndFlush(x);
        });

    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now)
                .ending(now.plusDays(1))
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());
    assertEquals(1, resultList.size());
    assertTrue(resultList.contains(recent));
  }

  @TestTransaction
  @Test
  void testFilterByMostRecentSubscriptionWithinReportWindow() {
    // A renewal adds a newer segment while the original still covers earlier windows; renewals
    // do not end-date the original segment.
    var original = createSubscription("org123", "sub123", "seller123");
    original.setStartDate(now.minusDays(45).truncatedTo(ChronoUnit.SECONDS));
    original.setEndDate(now.plusYears(1));

    var renewal = createSubscription("org123", "sub123", "seller123");
    renewal.setStartDate(now.minusDays(5).truncatedTo(ChronoUnit.SECONDS));
    renewal.setEndDate(now.plusYears(1));

    var offering =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(offering);

    List.of(original, renewal)
        .forEach(x -> {
          x.setOffering(offering);
          subscriptionRepo.persistAndFlush(x);
        });

    // A window covered only by the original segment must keep reporting it.
    var pastWindow =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now.minusDays(40))
                .ending(now.minusDays(10))
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());
    assertEquals(1, pastWindow.size());
    assertTrue(pastWindow.contains(original));

    // A window after the renewal start reports the renewed (most recent) segment.
    var currentWindow =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now.minusDays(4))
                .ending(now.plusDays(1))
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());
    assertEquals(1, currentWindow.size());
    assertTrue(currentWindow.contains(renewal));
  }

  @TestTransaction
  @Test
  void testFindSegmentsByCriteriaReturnsEverySegmentActiveInWindow() {
    // The capacity report resolves the effective segment per snapshot day, so the query must
    // return every segment active in the window instead of deduplicating to the most recent.
    var original = createSubscription("org123", "sub123", "seller123");
    original.setStartDate(now.minusDays(45).truncatedTo(ChronoUnit.SECONDS));
    original.setEndDate(now.plusYears(1));

    var renewal = createSubscription("org123", "sub123", "seller123");
    renewal.setStartDate(now.minusDays(5).truncatedTo(ChronoUnit.SECONDS));
    renewal.setEndDate(now.plusYears(1));

    var offering =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(offering);

    List.of(original, renewal)
        .forEach(x -> {
          x.setOffering(offering);
          subscriptionRepo.persistAndFlush(x);
        });

    // A window spanning the renewal start: both segments are active, none is discarded.
    var spanningWindow =
        subscriptionRepo.findSegmentsByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now.minusDays(40))
                .ending(now.minusDays(3))
                .build());
    assertEquals(2, spanningWindow.size());
    assertTrue(spanningWindow.contains(original));
    assertTrue(spanningWindow.contains(renewal));

    // A window ending before the renewal start: only the covering segment is active.
    var pastWindow =
        subscriptionRepo.findSegmentsByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now.minusDays(40))
                .ending(now.minusDays(10))
                .build());
    assertEquals(1, pastWindow.size());
    assertTrue(pastWindow.contains(original));
  }

  @TestTransaction
  @Test
  void testFindSegmentsByCriteriaDoesNotFilterSegmentsByMetric() {
    // Metric eligibility is segment-varying: a renewal may drop the metric the original segment
    // had. The query must return both segments so the capacity report can resolve the effective
    // segment per day before applying the metric filter. Pre-filtering here would discard the
    // renewal and make the report fall back to the original segment's obsolete capacity.
    var original = createSubscription("org123", "sub123", "seller123");
    original.setStartDate(now.minusDays(45).truncatedTo(ChronoUnit.SECONDS));
    original.setEndDate(now.plusYears(1));
    original.getSubscriptionMeasurements().put(physicalCores, 8.0);

    var renewal = createSubscription("org123", "sub123", "seller123");
    renewal.setStartDate(now.minusDays(5).truncatedTo(ChronoUnit.SECONDS));
    renewal.setEndDate(now.plusYears(1));
    renewal
        .getSubscriptionMeasurements()
        .put(createMeasurementKey("PHYSICAL", MetricId.fromString("Sockets")), 4.0);

    var offering =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(offering);

    List.of(original, renewal)
        .forEach(x -> {
          x.setOffering(offering);
          subscriptionRepo.persistAndFlush(x);
        });

    var segments =
        subscriptionRepo.findSegmentsByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now.minusDays(40))
                .ending(now.minusDays(3))
                .metricId(CORES)
                .build());
    assertEquals(2, segments.size());
    assertTrue(segments.contains(original));
    assertTrue(segments.contains(renewal));
  }

  @TestTransaction
  @Test
  void testFindSegmentsByCriteriaDoesNotFilterSegmentsBySlaUsageOrBillingAccount() {
    // SLA, usage and billing-account eligibility are segment-varying: a renewal may change them.
    // The query must return both segments so the capacity report can resolve the effective
    // segment per day before applying those filters. Pre-filtering here would discard the
    // renewal and make the report fall back to the original segment's capacity.
    var original = createSubscription("org123", "sub123", "account1");
    original.setStartDate(now.minusDays(45).truncatedTo(ChronoUnit.SECONDS));
    original.setEndDate(now.plusYears(1));

    var renewal = createSubscription("org123", "sub123", "account2");
    renewal.setStartDate(now.minusDays(5).truncatedTo(ChronoUnit.SECONDS));
    renewal.setEndDate(now.plusYears(1));

    var standardOffering =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    var premiumOffering =
        createOffering("testSku2", "rosa", 1, ServiceLevel.PREMIUM, Usage.DEVELOPMENT_TEST, "ocp");
    offeringRepo.persist(standardOffering);
    offeringRepo.persist(premiumOffering);

    original.setOffering(standardOffering);
    renewal.setOffering(premiumOffering);
    List.of(original, renewal).forEach(subscriptionRepo::persistAndFlush);

    // The criteria match only the renewal, but both segments must be returned: the
    // original still covers the days before the renewal start.
    var segments =
        subscriptionRepo.findSegmentsByCriteria(
            DbReportCriteria.builder()
                .orgId("org123")
                .beginning(now.minusDays(40))
                .ending(now.minusDays(3))
                .serviceLevel(ServiceLevel.PREMIUM)
                .usage(Usage.DEVELOPMENT_TEST)
                .billingAccountId("account2")
                .build());
    assertEquals(2, segments.size());
    assertTrue(segments.contains(original));
    assertTrue(segments.contains(renewal));
  }

  @TestTransaction
  @Test
  void testMatchesOnFirstPartOfMultipartBillingAccountId() {
    OfferingEntity o1 =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(o1);

    SubscriptionEntity subscription1 =
        createSubscription("1", "123", "providerTenantId;providerSubscriptionId");
    SubscriptionEntity subscription2 = createSubscription("1", "124", "providerTenantId");
    subscription1.setOffering(o1);
    subscription2.setOffering(o1);
    List.of(subscription1, subscription2).forEach(subscriptionRepo::persistAndFlush);

    String productTag = "rosa";
    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .productTag(productTag)
                .serviceLevel(ServiceLevel.STANDARD)
                .usage(Usage.PRODUCTION)
                .billingProvider(BillingProvider._ANY)
                .billingAccountId("providerTenantId")
                .beginning(now)
                .ending(now)
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());

    assertEquals(2, resultList.size());
  }

  @TestTransaction
  @Test
  void testMatchesOnBothPartsOfMultipartBillingAccountId() {
    OfferingEntity o1 =
        createOffering("testSku1", "rosa", 1, ServiceLevel.STANDARD, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(o1);

    SubscriptionEntity subscription1 =
        createSubscription("1", "123", "providerTenantId;providerSubscriptionId");
    SubscriptionEntity subscription2 = createSubscription("1", "124", "providerTenantId");
    subscription1.setOffering(o1);
    subscription2.setOffering(o1);
    List.of(subscription1, subscription2).forEach(subscriptionRepo::persistAndFlush);

    String productTag = "rosa";
    var resultList =
        subscriptionRepo.findByCriteria(
            DbReportCriteria.builder()
                .productTag(productTag)
                .serviceLevel(ServiceLevel.STANDARD)
                .usage(Usage.PRODUCTION)
                .billingProvider(BillingProvider._ANY)
                .billingAccountId("providerTenantId;providerSubscriptionId")
                .beginning(now)
                .ending(now)
                .build(),
            Sort.by(SubscriptionEntity_.START_DATE).descending());

    assertEquals(1, resultList.size());
    assertEquals(
        "providerTenantId;providerSubscriptionId", resultList.get(0).getBillingAccountId());
  }

  @TestTransaction
  @Test
  void findsAllSubscriptionsForProductTag() {
    var expectedProductTag = "testProductTag";
    OfferingEntity mct3718 =
        createOffering(
            "MCT3718",
            expectedProductTag,
            1066,
            ServiceLevel.SELF_SUPPORT,
            Usage.PRODUCTION,
            "ROLE");
    offeringRepo.persist(mct3718);

    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription =
          createSubscription("1", String.valueOf(new Random().nextInt()), "sellerAcctId");
      subscription.setOffering(mct3718);
      subscriptionRepo.persistAndFlush(subscription);
    }
    var criteria = DbReportCriteria.builder().productTag(expectedProductTag).build();

    var result = subscriptionRepo.findByCriteria(criteria);
    assertEquals(5, result.size());
  }

  @TestTransaction
  @Test
  void testFindBillingAccountInfo() {
    var expectedOrgId = "123";
    OfferingEntity rosa =
        createOffering(
            "MCT3718", "rosa", 1066, ServiceLevel.SELF_SUPPORT, Usage.PRODUCTION, "ROLE");
    offeringRepo.persist(rosa);

    OfferingEntity openshift =
        createOffering(
            "MW3362",
            "OpenShift-dedicated-metrics",
            236,
            ServiceLevel.SELF_SUPPORT,
            Usage.PRODUCTION,
            "ROLE");
    offeringRepo.persist(openshift);

    var expectedBillingAccountIds = new ArrayList<String>();
    var notExpectedBillingAccountIds = new ArrayList<String>();
    // Create subscriptions for our expected orgId and product_tag
    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription =
          createSubscription(
              expectedOrgId, String.valueOf(new Random().nextInt()), "expectedSellerAcctId" + i);
      subscription.setOffering(rosa);
      subscriptionRepo.persistAndFlush(subscription);
      expectedBillingAccountIds.add(subscription.getBillingAccountId());
    }
    // Create subscriptions for our expected orgId and different product_tag
    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription =
          createSubscription(
              expectedOrgId, String.valueOf(new Random().nextInt()), "unexpectedSellerAcctId" + i);
      subscription.setOffering(openshift);
      subscriptionRepo.persistAndFlush(subscription);
      notExpectedBillingAccountIds.add(subscription.getBillingAccountId());
    }
    // Create subscriptions for a different orgId and the expected product_tag
    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription =
          createSubscription("2", String.valueOf(new Random().nextInt()), "NotMySellerAcctId" + i);
      subscription.setOffering(rosa);
      subscriptionRepo.persistAndFlush(subscription);
      notExpectedBillingAccountIds.add(subscription.getBillingAccountId());
    }
    // Create subscriptions that have expected orgId and product_tag but are expired
    for (int i = 0; i < 5; i++) {
      SubscriptionEntity subscription =
          createOldSubscription(
              expectedOrgId, String.valueOf(new Random().nextInt()), "oldSellerAcctId" + i);
      subscription.setOffering(rosa);
      subscriptionRepo.persistAndFlush(subscription);
      notExpectedBillingAccountIds.add(subscription.getBillingAccountId());
    }

    SubscriptionEntity subscription =
        createActiveSubscriptionWithNoEndDate(
            expectedOrgId, String.valueOf(new Random().nextInt()), "expectedSellerAcctId123");
    subscription.setOffering(rosa);
    subscriptionRepo.persistAndFlush(subscription);
    expectedBillingAccountIds.add(subscription.getBillingAccountId());

    SubscriptionEntity futureSubscription =
        futureSubscriptionWithEndDate(
            expectedOrgId, String.valueOf(new Random().nextInt()), "futureSellerAcctId123");
    subscription.setOffering(rosa);
    subscriptionRepo.persistAndFlush(futureSubscription);
    notExpectedBillingAccountIds.add(subscription.getBillingAccountId());

    SubscriptionEntity futureSubscription2 =
        futureSubscriptionWithNoEndDate(
            expectedOrgId, String.valueOf(new Random().nextInt()), "futureSellerAcctId1234");
    subscription.setOffering(rosa);
    subscriptionRepo.persistAndFlush(futureSubscription2);
    notExpectedBillingAccountIds.add(subscription.getBillingAccountId());

    var result = subscriptionRepo.findBillingAccountInfo(expectedOrgId, Optional.of("rosa"));
    assertEquals(6, result.size());
    var resultBillingAccountIds =
        result.stream().map(BillingAccountInfoDTO::billingAccountId).collect(Collectors.toSet());
    assertTrue(resultBillingAccountIds.containsAll(expectedBillingAccountIds));
    assertFalse(resultBillingAccountIds.containsAll(notExpectedBillingAccountIds));
  }

  @TestTransaction
  @Test
  void findBillingAccountInfoWithoutProductTag() {
    var expectedOrgId = "123";
    OfferingEntity rosa =
        createOffering(
            "MCT3718", "rosa", 1066, ServiceLevel.SELF_SUPPORT, Usage.PRODUCTION, "ROLE");
    offeringRepo.persist(rosa);

    OfferingEntity openshift =
        createOffering(
            "MW3362",
            "OpenShift-dedicated-metrics",
            236,
            ServiceLevel.SELF_SUPPORT,
            Usage.PRODUCTION,
            "ROLE");
    offeringRepo.persist(openshift);

    var expectedBillingAccountIds = new ArrayList<String>();
    // Create subscriptions for our expected orgId and rosa tag
    for (int i = 0; i < 2; i++) {
      SubscriptionEntity subscription =
          createSubscription(
              expectedOrgId, String.valueOf(new Random().nextInt()), "expectedSellerAcctId" + i);
      subscription.setOffering(rosa);
      subscriptionRepo.persistAndFlush(subscription);
      expectedBillingAccountIds.add(subscription.getBillingAccountId());
    }
    // Create subscriptions for our expected orgId and openshift tag
    for (int i = 0; i < 2; i++) {
      SubscriptionEntity subscription =
          createSubscription(
              expectedOrgId,
              String.valueOf(new Random().nextInt()),
              "otherExpectedSellerAcctId" + i);
      subscription.setOffering(openshift);
      subscriptionRepo.persistAndFlush(subscription);
      expectedBillingAccountIds.add(subscription.getBillingAccountId());
    }

    var result = subscriptionRepo.findBillingAccountInfo(expectedOrgId, Optional.empty());
    assertEquals(4, result.size());
    var resultBillingAccountIds =
        result.stream().map(BillingAccountInfoDTO::billingAccountId).collect(Collectors.toSet());
    assertTrue(resultBillingAccountIds.containsAll(expectedBillingAccountIds));
  }

  private OfferingEntity persistRosaOffering(String sku) {
    OfferingEntity offering =
        createOffering(sku, PRODUCT_TAG, 1, ServiceLevel.PREMIUM, Usage.PRODUCTION, "ocp");
    offeringRepo.persist(offering);
    return offering;
  }

  private SubscriptionEntity persistAwsSubscriptionWithContractLicense(
      OfferingEntity offering, String subId, String licenseId) {
    SubscriptionEntity subscription = createSubscription("org123", subId, BILLING_ACCOUNT_ID);
    subscription.setOffering(offering);
    subscription.setBillingProvider(BillingProvider.AWS);
    subscriptionRepo.persist(subscription);
    contractRepo.persistAndFlush(
        ContractEntity.builder()
            .uuid(UUID.randomUUID())
            .orgId(subscription.getOrgId())
            .subscriptionNumber(subscription.getSubscriptionNumber())
            .startDate(subscription.getStartDate())
            .endDate(subscription.getEndDate())
            .lastUpdated(now)
            .offering(offering)
            .billingProvider("aws")
            .billingAccountId(BILLING_ACCOUNT_ID)
            .vendorProductCode("product-code")
            .licenseId(licenseId)
            .build());
    return subscription;
  }

  private SubscriptionEntity persistAwsSubscriptionWithSubscriptionLicense(
      OfferingEntity offering, String subId, String licenseId) {
    SubscriptionEntity subscription = createSubscription("org123", subId, BILLING_ACCOUNT_ID);
    subscription.setOffering(offering);
    subscription.setBillingProvider(BillingProvider.AWS);
    subscription.setLicenseId(licenseId);
    subscriptionRepo.persistAndFlush(subscription);
    return subscription;
  }

  private List<SubscriptionEntity> findByLicenseId(
      String licenseId, boolean useSubscriptionLicenseId) {
    return subscriptionRepo.findByCriteria(
        DbReportCriteria.builder()
            .orgId("org123")
            .productTag(PRODUCT_TAG)
            .billingProvider(BillingProvider.AWS)
            .billingAccountId(BILLING_ACCOUNT_ID)
            .licenseId(licenseId)
            .useSubscriptionLicenseId(useSubscriptionLicenseId)
            .beginning(now)
            .ending(now)
            .build());
  }

  private OfferingEntity createOffering(String sku, int productId) {
    return OfferingEntity.builder()
        .sku(sku)
        .productIds(Set.of(productId))
        .productTags(Set.of(PRODUCT_TAG))
        .build();
  }

  private OfferingEntity createOffering(
      String sku, String productTag, int productId, ServiceLevel sla, Usage usage, String role) {
    return OfferingEntity.builder()
        .sku(sku)
        .productIds(Set.of(productId))
        .serviceLevel(sla)
        .usage(usage)
        .role(role)
        .productTags(Set.of(productTag))
        .build();
  }

  private SubscriptionEntity createSubscription(String orgId) {
    String subId = String.valueOf(new Random().nextInt());
    SubscriptionEntity subscription = new SubscriptionEntity();
    subscription.setBillingProviderId("bananas");
    subscription.setSubscriptionNumber(subId);
    subscription.setOrgId(orgId);
    subscription.setQuantity(4L);
    subscription.setStartDate(OffsetDateTime.now());
    subscription.setEndDate(OffsetDateTime.now().plusDays(30));
    subscription.setBillingProvider(BillingProvider.RED_HAT);
    subscription.setBillingAccountId(BILLING_ACCOUNT_ID);

    return subscription;
  }

  private SubscriptionEntity createSubscription(
      String orgId, String subId, String billingAccountId) {

    // Truncate to avoid issues around nanosecond mismatches -- HSQLDB doesn't store timestamps
    // at the same resolution as the JVM
    OffsetDateTime startDate = now.truncatedTo(ChronoUnit.SECONDS);
    return createSubscription(orgId, subId, billingAccountId, startDate, startDate.plusDays(30));
  }

  private SubscriptionEntity createOldSubscription(
      String orgId, String subId, String billingAccountId) {

    // Truncate to avoid issues around nanosecond mismatches -- HSQLDB doesn't store timestamps
    // at the same resolution as the JVM
    OffsetDateTime startDate = now.truncatedTo(ChronoUnit.SECONDS);
    return createSubscription(
        orgId,
        subId,
        billingAccountId,
        startDate.minusYears(1),
        startDate.plusDays(30).minusYears(1));
  }

  private SubscriptionEntity createActiveSubscriptionWithNoEndDate(
      String orgId, String subId, String billingAccountId) {

    // Truncate to avoid issues around nanosecond mismatches -- HSQLDB doesn't store timestamps
    // at the same resolution as the JVM
    OffsetDateTime startDate = now.truncatedTo(ChronoUnit.SECONDS);
    return createSubscription(orgId, subId, billingAccountId, startDate.minusYears(1), null);
  }

  private SubscriptionEntity futureSubscriptionWithNoEndDate(
      String orgId, String subId, String billingAccountId) {

    // Truncate to avoid issues around nanosecond mismatches -- HSQLDB doesn't store timestamps
    // at the same resolution as the JVM
    OffsetDateTime startDate = now.truncatedTo(ChronoUnit.SECONDS);
    return createSubscription(orgId, subId, billingAccountId, startDate.plusDays(30), null);
  }

  private SubscriptionEntity futureSubscriptionWithEndDate(
      String orgId, String subId, String billingAccountId) {

    // Truncate to avoid issues around nanosecond mismatches -- HSQLDB doesn't store timestamps
    // at the same resolution as the JVM
    OffsetDateTime startDate = now.truncatedTo(ChronoUnit.SECONDS);
    return createSubscription(
        orgId, subId, billingAccountId, startDate.plusDays(30), startDate.plusDays(60));
  }

  private SubscriptionEntity createSubscription(
      String orgId,
      String subId,
      String billingAccountId,
      OffsetDateTime startDate,
      OffsetDateTime endDate) {

    SubscriptionEntity subscription = new SubscriptionEntity();
    subscription.setBillingProviderId("bananas");
    subscription.setSubscriptionNumber(subId);
    subscription.setOrgId(orgId);
    subscription.setQuantity(4L);
    subscription.setStartDate(startDate);
    subscription.setEndDate(endDate);
    subscription.setBillingProvider(BillingProvider.RED_HAT);
    subscription.setBillingAccountId(billingAccountId);

    return subscription;
  }
}
