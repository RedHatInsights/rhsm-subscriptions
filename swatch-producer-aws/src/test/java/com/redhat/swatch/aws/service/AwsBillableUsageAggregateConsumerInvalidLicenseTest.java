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
package com.redhat.swatch.aws.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.redhat.swatch.aws.config.FeatureFlags;
import com.redhat.swatch.aws.service.AwsBillableUsageAggregateConsumerInvalidLicenseTest.SendRetriesProfile;
import com.redhat.swatch.clients.contracts.api.model.AwsUsageContext;
import com.redhat.swatch.clients.contracts.api.resources.ApiException;
import com.redhat.swatch.clients.contracts.api.resources.DefaultApi;
import com.redhat.swatch.configuration.registry.Usage;
import com.redhat.swatch.configuration.util.MetricIdUtils;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.candlepin.subscriptions.billable.usage.BillableUsage;
import org.candlepin.subscriptions.billable.usage.BillableUsageAggregate;
import org.candlepin.subscriptions.billable.usage.BillableUsageAggregateKey;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.marketplacemetering.MarketplaceMeteringClient;
import software.amazon.awssdk.services.marketplacemetering.model.BatchMeterUsageRequest;
import software.amazon.awssdk.services.marketplacemetering.model.InvalidLicenseException;

/**
 * Runs with {@code AWS_SEND_RETRIES=3} so a missing {@code abortOn} would call AWS again. {@link
 * QuarkusTestProfile} is class-scoped, so this stays separate from the tests that expect the
 * default of zero retries.
 */
@QuarkusTest
@TestProfile(SendRetriesProfile.class)
class AwsBillableUsageAggregateConsumerInvalidLicenseTest {

  private static final AwsUsageContext AWS_USAGE_CONTEXT =
      new AwsUsageContext()
          .rhSubscriptionNumber("sub-number")
          .customerId("customer")
          .customerAwsAccountId("123456789012")
          .productCode("product")
          .subscriptionStartDate(OffsetDateTime.MIN);

  @InjectMock @RestClient DefaultApi contractsApi;
  @InjectMock AwsMarketplaceMeteringClientFactory clientFactory;
  @InjectMock BillableUsageStatusProducer billableUsageStatusProducer;
  @InjectMock FeatureFlags featureFlags;
  @Inject AwsBillableUsageAggregateConsumer consumer;

  private MarketplaceMeteringClient meteringClient;

  @BeforeEach
  void setup() {
    meteringClient = mock(MarketplaceMeteringClient.class);
    when(clientFactory.buildMarketplaceMeteringClient(any())).thenReturn(meteringClient);
    when(featureFlags.useLicense()).thenReturn(false);
  }

  @Test
  void whenInvalidLicenseExceptionThenSetInvalidLicenseErrorCode() throws ApiException {
    when(featureFlags.useLicense()).thenReturn(true);
    String licenseId = "arn:aws:license-manager:us-east-1:123:license:expired";
    BillableUsageAggregate aggregate = createAggregateWithLicense(licenseId);
    when(contractsApi.getAwsUsageContext(any(), any(), any(), any(), any(), any(), eq(licenseId)))
        .thenReturn(AWS_USAGE_CONTEXT);
    when(meteringClient.batchMeterUsage(any(BatchMeterUsageRequest.class)))
        .thenThrow(
            InvalidLicenseException.builder()
                .message("Provide valid, active LicenseArns for a single product and retry.")
                .statusCode(400)
                .build());

    consumer.process(aggregate);

    verify(meteringClient, times(1)).batchMeterUsage(any(BatchMeterUsageRequest.class));
    verify(meteringClient).close();
    verify(billableUsageStatusProducer)
        .emitStatus(
            argThat(usage ->
                BillableUsage.Status.FAILED.equals(usage.getStatus())
                    && BillableUsage.ErrorCode.MARKETPLACE_INVALID_LICENSE.equals(
                        usage.getErrorCode())
                    && licenseId.equals(usage.getLicenseId())));
  }

  public static class SendRetriesProfile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.of("AWS_SEND_RETRIES", "3");
    }
  }

  private static BillableUsageAggregate createAggregateWithLicense(String licenseId) {
    var aggregate = new BillableUsageAggregate();
    aggregate.setAggregateId(UUID.randomUUID());
    aggregate.setWindowTimestamp(OffsetDateTime.now(Clock.systemUTC()));
    aggregate.setTotalValue(new BigDecimal("42"));
    aggregate.setLicenseId(licenseId);
    aggregate.setAggregateKey(
        new BillableUsageAggregateKey(
            "testOrg",
            "rosa",
            MetricIdUtils.getInstanceHours().toUpperCaseFormatted(),
            BillableUsage.Sla.PREMIUM.value(),
            Usage.PRODUCTION.getValue(),
            BillableUsage.BillingProvider.AWS.value(),
            "testBillingAccountId"));
    return aggregate;
  }
}
