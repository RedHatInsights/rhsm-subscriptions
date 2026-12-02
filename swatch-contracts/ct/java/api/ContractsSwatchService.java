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
package api;

import static com.redhat.swatch.component.tests.utils.SwatchUtils.SECURITY_HEADERS;
import static com.redhat.swatch.component.tests.utils.SwatchUtils.securityHeadersWithServiceRole;
import static org.apache.hc.core5.http.HttpStatus.SC_OK;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.redhat.swatch.component.tests.api.SwatchService;
import com.redhat.swatch.component.tests.utils.JsonUtils;
import com.redhat.swatch.contract.test.model.CapacityReportByMetricId;
import com.redhat.swatch.contract.test.model.ContractRequest;
import com.redhat.swatch.contract.test.model.GranularityType;
import com.redhat.swatch.contract.test.model.ReportCategory;
import com.redhat.swatch.contract.test.model.ServiceLevelType;
import com.redhat.swatch.contract.test.model.SkuCapacityReportV1;
import com.redhat.swatch.contract.test.model.SkuCapacityReportV2;
import com.redhat.swatch.contract.test.model.SkuCapacityV2;
import com.redhat.swatch.contract.test.model.UsageType;
import domain.BillingProvider;
import domain.Contract;
import domain.Product;
import domain.Subscription;
import io.restassured.common.mapper.TypeRef;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.hc.core5.http.HttpStatus;
import utils.ContractRequestMapper;
import utils.SubscriptionRequestMapper;

public class ContractsSwatchService extends SwatchService {

  private static final String ENDPOINT_PREFIX = "/api/swatch-contracts/internal";
  private static final String SYNC_ALL_OFFERINGS_ENDPOINT = ENDPOINT_PREFIX + "/rpc/offerings/sync";
  private static final String OFFERING_SYNC_ENDPOINT = SYNC_ALL_OFFERINGS_ENDPOINT + "/%s";
  private static final String RESET_DATA_ENDPOINT = ENDPOINT_PREFIX + "/rpc/reset/%s";
  private static final String CONTRACTS_ENDPOINT = ENDPOINT_PREFIX + "/contracts";
  private static final String SUBSCRIPTIONS_ENDPOINT = ENDPOINT_PREFIX + "/subscriptions";
  private static final String GET_SKU_CAPACITY_REPORT_V1_ENDPOINT =
      "/api/rhsm-subscriptions/v1/subscriptions/products/{product_id}";
  private static final String GET_SKU_CAPACITY_REPORT_V2_ENDPOINT =
      "/api/rhsm-subscriptions/v2/subscriptions/products/{product_id}";
  private static final String CAPACITY_REPORT_ENDPOINT =
      "/api/rhsm-subscriptions/v1/capacity/products/{product_id}/{metric_id}";
  private static final String BILLING_ACCOUNT_IDS_ENDPOINT =
      "/api/swatch-contracts/v1/subscriptions/billing_account_ids";
  private static final String TERMINATE_SUBSCRIPTION_ENDPOINT =
      ENDPOINT_PREFIX + "/subscriptions/terminate/{subscription_number}";
  private static final String SYNC_CONTRACTS_BY_ORG_ENDPOINT =
      ENDPOINT_PREFIX + "/rpc/sync/contracts/%s";
  private static final String SYNC_ALL_CONTRACTS_ENDPOINT = ENDPOINT_PREFIX + "/rpc/contracts/sync";
  private static final String SYNC_ALL_SUBSCRIPTIONS_ENDPOINT =
      ENDPOINT_PREFIX + "/rpc/subscriptions/sync";
  private static final String AWS_USAGE_CONTEXT_ENDPOINT =
      SUBSCRIPTIONS_ENDPOINT + "/awsUsageContext";
  private static final String AZURE_USAGE_CONTEXT_ENDPOINT =
      SUBSCRIPTIONS_ENDPOINT + "/azureUsageContext";
  private static final String SYNC_SUBSCRIPTIONS_FOR_CONTRACTS_BY_ORG_ENDPOINT =
      ENDPOINT_PREFIX + "/rpc/sync/contracts/%s/subscriptions";
  private static final String SKU_PRODUCT_TAGS_ENDPOINT =
      ENDPOINT_PREFIX + "/offerings/%s/product_tags";
  private static final String TAG_METRICS_ENDPOINT = ENDPOINT_PREFIX + "/tags/%s/metrics";
  private static final String FORCE_RECONCILE_OFFERING_ENDPOINT =
      ENDPOINT_PREFIX + "/rpc/offerings/reconcile/%s";

  public Response syncAllOfferings() {
    return given().headers(SECURITY_HEADERS).when().post(SYNC_ALL_OFFERINGS_ENDPOINT);
  }

  public Response syncOffering(String sku) {
    Objects.requireNonNull(sku, "sku must not be null");

    String endpoint = String.format(OFFERING_SYNC_ENDPOINT, sku);
    return given().headers(SECURITY_HEADERS).when().post(endpoint);
  }

  public List<com.redhat.swatch.contract.test.model.Contract> getContracts(Contract contract) {
    Objects.requireNonNull(contract.getOrgId(), "orgId must not be null");
    Objects.requireNonNull(contract.getBillingProvider(), "billingProvider must not be null");
    Objects.requireNonNull(contract.getBillingAccountId(), "billingAccountId must not be null");
    Objects.requireNonNull(contract.getProduct().getName(), "productTag must not be null");

    return getContracts(
        Map.of(
            "org_id",
            contract.getOrgId(),
            "billing_provider",
            contract.getBillingProvider().toApiModel(),
            "billing_account_id",
            contract.getBillingAccountId(),
            "product_tag",
            contract.getProduct().getName()));
  }

  public List<com.redhat.swatch.contract.test.model.Contract> getContractsByOrgId(String orgId) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    return getContracts(Map.of("org_id", orgId));
  }

  public List<com.redhat.swatch.contract.test.model.Contract> getContractsByOrgIdAndTimestamp(
      String orgId, OffsetDateTime timestamp) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(timestamp, "timestamp must not be null");
    return getContracts(Map.of("org_id", orgId, "timestamp", timestamp.toString()));
  }

  public List<com.redhat.swatch.contract.test.model.Contract> getContractsByOrgIdAndBillingProvider(
      String orgId, BillingProvider billingProvider) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(billingProvider, "billingProvider must not be null");
    return getContracts(Map.of("org_id", orgId, "billing_provider", billingProvider.toApiModel()));
  }

  public List<com.redhat.swatch.contract.test.model.Contract>
      getContractsByOrgIdAndBillingAccountId(String orgId, String billingAccountId) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(billingAccountId, "billingAccountId must not be null");
    return getContracts(Map.of("org_id", orgId, "billing_account_id", billingAccountId));
  }

  public List<com.redhat.swatch.contract.test.model.Contract>
      getContractsByOrgIdAndVendorProductCode(String orgId, String vendorProductCode) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(vendorProductCode, "vendorProductCode must not be null");
    return getContracts(Map.of("org_id", orgId, "vendor_product_code", vendorProductCode));
  }

  public List<com.redhat.swatch.contract.test.model.Contract> getContractsByOrgIdAndProductTag(
      String orgId, String productTag) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(productTag, "productTag must not be null");
    return getContracts(Map.of("org_id", orgId, "product_tag", productTag));
  }

  public List<com.redhat.swatch.contract.test.model.Contract>
      getContractsByOrgIdAndBillingProviderAndTimestamp(
          String orgId, BillingProvider billingProvider, OffsetDateTime timestamp) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(billingProvider, "billingProvider must not be null");
    Objects.requireNonNull(timestamp, "timestamp must not be null");
    return getContracts(
        Map.of(
            "org_id",
            orgId,
            "billing_provider",
            billingProvider.toApiModel(),
            "timestamp",
            timestamp.toString()));
  }

  public Response createContract(Contract contract) {
    Objects.requireNonNull(contract, "contract must not be null");

    ContractRequest contractRequest = ContractRequestMapper.buildContractRequest(contract);
    return createContract(contractRequest);
  }

  public Response createContract(ContractRequest contractRequest) {
    Objects.requireNonNull(contractRequest, "contractRequest must not be null");

    return given()
        .headers(SECURITY_HEADERS)
        .contentType("application/json")
        .body(contractRequest)
        .when()
        .post(CONTRACTS_ENDPOINT);
  }

  public Response deleteDataForOrg(String orgId) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    return given().headers(SECURITY_HEADERS).delete(RESET_DATA_ENDPOINT.formatted(orgId));
  }

  public Response deleteContract(String contractUuid) {
    Objects.requireNonNull(contractUuid, "contractUuid must not be null");
    return given().headers(SECURITY_HEADERS).when().delete(CONTRACTS_ENDPOINT + "/" + contractUuid);
  }

  public List<com.redhat.swatch.contract.test.model.Subscription> getSubscriptionsByOrgId(
      String orgId) {
    return given()
        .headers(SECURITY_HEADERS)
        .when()
        .queryParam("org_id", orgId)
        .get(SUBSCRIPTIONS_ENDPOINT)
        .then()
        .statusCode(HttpStatus.SC_OK)
        .extract()
        .as(new TypeRef<>() {});
  }

  public Response saveSubscriptions(Subscription... subscriptions) {
    return saveSubscriptions(true, subscriptions);
  }

  public Response saveSubscriptions(Boolean reconcileCapacity, Subscription... subscriptions) {
    Objects.requireNonNull(subscriptions, "subscriptions must not be null");

    var list =
        Stream.of(subscriptions).map(SubscriptionRequestMapper::buildSubscriptionRequest).toList();
    return given()
        .headers(SECURITY_HEADERS)
        .contentType(ContentType.JSON)
        .accept(ContentType.JSON)
        .queryParam("reconcileCapacity", reconcileCapacity)
        .body(JsonUtils.toJson(list))
        .when()
        .post(SUBSCRIPTIONS_ENDPOINT);
  }

  public Optional<SkuCapacityV2> getSkuCapacityByProductIdForOrgAndSku(
      Product product, String orgId, String sku) {
    Objects.requireNonNull(sku, "sku must not be null");
    SkuCapacityReportV2 report = getSkuCapacityByProductIdForOrg(product, orgId);
    assertNotNull(report.getData());
    return report.getData().stream().filter(d -> sku.equals(d.getSku())).findFirst();
  }

  public SkuCapacityReportV2 getSkuCapacityBySubscription(Subscription subscription) {
    Objects.requireNonNull(subscription, "subscription must not be null");
    return getSkuCapacityByProductIdForOrg(subscription.getProduct(), subscription.getOrgId());
  }

  public SkuCapacityReportV1 getSkuCapacityReportV1(Product product, String orgId) {
    Objects.requireNonNull(product, "product id must not be null");
    Objects.requireNonNull(orgId, "org id must not be null");

    return given()
        .headers(securityHeadersWithServiceRole(orgId))
        .accept("application/vnd.api+json")
        .pathParam("product_id", product.getName())
        .get(GET_SKU_CAPACITY_REPORT_V1_ENDPOINT)
        .then()
        .statusCode(SC_OK)
        .extract()
        .as(SkuCapacityReportV1.class);
  }

  public SkuCapacityReportV2 getSkuCapacityReportV2(Product product, String orgId) {
    return getSkuCapacityByProductIdForOrg(product, orgId);
  }

  public SkuCapacityReportV2 getSkuCapacityByProductIdForOrg(Product product, String orgId) {
    return getSkuCapacityByProductIdForOrg(product, orgId, null, null);
  }

  public SkuCapacityReportV2 getSkuCapacityByProductIdForOrg(
      Product product, String orgId, OffsetDateTime beginning, OffsetDateTime ending) {
    Objects.requireNonNull(product, "product id must not be null");
    Objects.requireNonNull(orgId, "org id must not be null");

    var request =
        given()
            .headers(securityHeadersWithServiceRole(orgId))
            .accept("application/vnd.api+json")
            .pathParam("product_id", product.getName());
    if (beginning != null) {
      request = request.queryParam("beginning", beginning.toString());
    }
    if (ending != null) {
      request = request.queryParam("ending", ending.toString());
    }
    return request
        .get(GET_SKU_CAPACITY_REPORT_V2_ENDPOINT)
        .then()
        .statusCode(SC_OK)
        .extract()
        .as(SkuCapacityReportV2.class);
  }

  public Response getSkuCapacityReportV1(Product product, Map<String, String> requestHeaders) {
    Objects.requireNonNull(product, "product must not be null");
    Objects.requireNonNull(requestHeaders, "requestHeaders must not be null");

    return given()
        .headers(requestHeaders)
        .accept("application/vnd.api+json")
        .pathParam("product_id", product.getName())
        .when()
        .get(GET_SKU_CAPACITY_REPORT_V1_ENDPOINT);
  }

  public Response getSkuCapacityReportV2(Product product, Map<String, String> requestHeaders) {
    Objects.requireNonNull(product, "product must not be null");
    Objects.requireNonNull(requestHeaders, "requestHeaders must not be null");

    return given()
        .headers(requestHeaders)
        .accept("application/vnd.api+json")
        .pathParam("product_id", product.getName())
        .when()
        .get(GET_SKU_CAPACITY_REPORT_V2_ENDPOINT);
  }

  public Response getCapacityReportByMetricId(
      Product product, String metricId, Map<String, String> requestHeaders) {
    Objects.requireNonNull(product, "product must not be null");
    Objects.requireNonNull(metricId, "metricId must not be null");
    Objects.requireNonNull(requestHeaders, "requestHeaders must not be null");

    OffsetDateTime ending = OffsetDateTime.now();
    OffsetDateTime beginning = ending.minusDays(1);
    return given()
        .headers(requestHeaders)
        .accept("application/vnd.api+json")
        .pathParam("product_id", product.getName())
        .pathParam("metric_id", metricId)
        .queryParam("beginning", beginning.toString())
        .queryParam("ending", ending.toString())
        .queryParam("granularity", GranularityType.DAILY)
        .when()
        .get(CAPACITY_REPORT_ENDPOINT);
  }

  public Response fetchBillingAccountIdsForOrg(String orgId, Map<String, String> requestHeaders) {
    return fetchBillingAccountIdsForOrg(orgId, null, requestHeaders);
  }

  public Response fetchBillingAccountIdsForOrg(
      String orgId, String productTag, Map<String, String> requestHeaders) {
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(requestHeaders, "requestHeaders must not be null");

    var request =
        given().headers(requestHeaders).accept("application/json").queryParam("org_id", orgId);
    if (productTag != null) {
      request = request.queryParam("product_tag", productTag);
    }
    return request.when().get(BILLING_ACCOUNT_IDS_ENDPOINT);
  }

  public CapacityReportByMetricId getCapacityReportByMetricId(
      Product product,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      GranularityType granularity,
      ReportCategory category) {
    return getCapacityReportByMetricId(
        product, orgId, metricId, beginning, ending, granularity, category, null, null, null);
  }

  public CapacityReportByMetricId getCapacityReportByMetricId(
      Product product,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      GranularityType granularity,
      ReportCategory category,
      ServiceLevelType sla,
      UsageType usage,
      String billingAccountId) {
    return getCapacityReportByMetricId(
        product,
        orgId,
        metricId,
        beginning,
        ending,
        granularity,
        category,
        sla,
        usage,
        billingAccountId,
        null,
        null);
  }

  public CapacityReportByMetricId getCapacityReportByMetricId(
      Product product,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      GranularityType granularity,
      Integer offset,
      Integer limit) {
    return getCapacityReportByMetricId(
        product,
        orgId,
        metricId,
        beginning,
        ending,
        granularity,
        null,
        null,
        null,
        null,
        offset,
        limit);
  }

  public CapacityReportByMetricId getCapacityReportByMetricId(
      Product product,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      GranularityType granularity,
      ReportCategory category,
      ServiceLevelType sla,
      UsageType usage,
      String billingAccountId,
      Integer offset,
      Integer limit) {
    Objects.requireNonNull(product, "product must not be null");
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(metricId, "metricId must not be null");
    Objects.requireNonNull(beginning, "beginning must not be null");
    Objects.requireNonNull(ending, "ending must not be null");
    Objects.requireNonNull(granularity, "granularity must not be null");

    var request =
        given()
            .headers(securityHeadersWithServiceRole(orgId))
            .accept("application/vnd.api+json")
            .pathParam("product_id", product.getName())
            .pathParam("metric_id", metricId)
            .queryParam("beginning", beginning.toString())
            .queryParam("ending", ending.toString())
            .queryParam("granularity", granularity);

    if (category != null) {
      request.queryParam("category", category);
    }
    if (sla != null) {
      request.queryParam("sla", sla);
    }
    if (usage != null) {
      request.queryParam("usage", usage);
    }
    if (billingAccountId != null) {
      request.queryParam("billing_account_id", billingAccountId);
    }

    if (offset != null) {
      request.queryParam("offset", offset);
    }

    if (limit != null) {
      request.queryParam("limit", limit);
    }

    return request
        .when()
        .get(CAPACITY_REPORT_ENDPOINT)
        .then()
        .statusCode(SC_OK)
        .and()
        .extract()
        .as(CapacityReportByMetricId.class);
  }

  /**
   * Get capacity report with raw query strings (for testing invalid values).
   *
   * @return Raw Response object for status code validation
   */
  public Response getCapacityReportByMetricIdRaw(
      Product product,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      String granularity,
      ReportCategory category) {
    return getCapacityReportByMetricIdRaw(
        product, orgId, metricId, beginning, ending, granularity, category, null, null);
  }

  public Response getCapacityReportByMetricIdRaw(
      Product product,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      String granularity,
      ReportCategory category,
      String sla,
      String usage) {
    Objects.requireNonNull(product, "product must not be null");
    return getCapacityReportByMetricIdRaw(
        product.getName(), orgId, metricId, beginning, ending, granularity, category, sla, usage);
  }

  public Response getCapacityReportByMetricIdRaw(
      String productId,
      String orgId,
      String metricId,
      OffsetDateTime beginning,
      OffsetDateTime ending,
      String granularity,
      ReportCategory category,
      String sla,
      String usage) {
    Objects.requireNonNull(productId, "productId must not be null");
    Objects.requireNonNull(orgId, "orgId must not be null");
    Objects.requireNonNull(metricId, "metricId must not be null");
    Objects.requireNonNull(beginning, "beginning must not be null");
    Objects.requireNonNull(ending, "ending must not be null");
    Objects.requireNonNull(granularity, "granularity must not be null");

    var request =
        given()
            .headers(securityHeadersWithServiceRole(orgId))
            .accept("application/vnd.api+json")
            .pathParam("product_id", productId)
            .pathParam("metric_id", metricId)
            .queryParam("beginning", beginning.toString())
            .queryParam("ending", ending.toString())
            .queryParam("granularity", granularity);

    if (category != null) {
      request.queryParam("category", category);
    }
    if (sla != null) {
      request.queryParam("sla", sla);
    }
    if (usage != null) {
      request.queryParam("usage", usage);
    }

    return request.when().get(CAPACITY_REPORT_ENDPOINT);
  }

  public Response terminateSubscription(Subscription subscription) {
    return terminateSubscription(subscription, OffsetDateTime.now());
  }

  public Response terminateSubscription(Subscription subscription, OffsetDateTime timestamp) {
    Objects.requireNonNull(subscription, "contract must not be null");
    Objects.requireNonNull(
        subscription.getSubscriptionNumber(), "subscriptionNumber must not be null");
    Objects.requireNonNull(timestamp, "timestamp must not be null");

    return given()
        .headers(SECURITY_HEADERS)
        .pathParam("subscription_number", subscription.getSubscriptionNumber())
        .queryParam("timestamp", timestamp.toString())
        .when()
        .post(TERMINATE_SUBSCRIPTION_ENDPOINT);
  }

  public Response syncContractsByOrg(String orgId) {
    Objects.requireNonNull(orgId, "orgId must not be null");

    String endpoint = SYNC_CONTRACTS_BY_ORG_ENDPOINT.formatted(orgId);
    return given().headers(SECURITY_HEADERS).when().post(endpoint);
  }

  public Response syncAllContracts() {
    return given().headers(SECURITY_HEADERS).when().post(SYNC_ALL_CONTRACTS_ENDPOINT);
  }

  public Response syncAllSubscriptions() {
    return given().headers(SECURITY_HEADERS).when().post(SYNC_ALL_SUBSCRIPTIONS_ENDPOINT);
  }

  public Response syncSubscriptionsForContractsByOrg(String orgId) {
    Objects.requireNonNull(orgId, "orgId must not be null");

    String endpoint = SYNC_SUBSCRIPTIONS_FOR_CONTRACTS_BY_ORG_ENDPOINT.formatted(orgId);
    return given().headers(SECURITY_HEADERS).when().post(endpoint);
  }

  public Response getSkuProductTags(String sku) {
    Objects.requireNonNull(sku, "sku must not be null");

    String endpoint = String.format(SKU_PRODUCT_TAGS_ENDPOINT, sku);
    return given().headers(SECURITY_HEADERS).accept("application/json").when().get(endpoint);
  }

  public Response getTagMetrics(String tag) {
    Objects.requireNonNull(tag, "tag must not be null");

    String endpoint = String.format(TAG_METRICS_ENDPOINT, tag);
    return given().headers(SECURITY_HEADERS).accept("application/json").when().get(endpoint);
  }

  public Response forceReconcileOffering(String sku) {
    Objects.requireNonNull(sku, "sku must not be null");

    String endpoint = String.format(FORCE_RECONCILE_OFFERING_ENDPOINT, sku);
    return given().headers(SECURITY_HEADERS).when().post(endpoint);
  }

  public Response getAwsUsageContext(
      String orgId,
      Product product,
      OffsetDateTime date,
      ServiceLevelType sla,
      UsageType usage,
      String awsAccountId) {
    return getAwsUsageContext(orgId, product, date, sla, usage, awsAccountId, null);
  }

  public Response getAwsUsageContext(
      String orgId,
      Product product,
      OffsetDateTime date,
      ServiceLevelType sla,
      UsageType usage,
      String awsAccountId,
      String licenseId) {
    Objects.requireNonNull(product, "product must not be null");
    Objects.requireNonNull(date, "date must not be null");

    var request =
        given()
            .headers(SECURITY_HEADERS)
            .queryParam("productId", product.getName())
            .queryParam("date", date.toString());
    if (orgId != null) {
      request.queryParam("orgId", orgId);
    }
    if (sla != null) {
      request.queryParam("sla", sla);
    }
    if (usage != null) {
      request.queryParam("usage", usage);
    }
    if (awsAccountId != null) {
      request.queryParam("awsAccountId", awsAccountId);
    }
    if (licenseId != null) {
      request.queryParam("licenseId", licenseId);
    }
    return request.when().get(AWS_USAGE_CONTEXT_ENDPOINT);
  }

  public Response getAzureMarketplaceContext(
      String orgId,
      Product product,
      OffsetDateTime date,
      ServiceLevelType sla,
      UsageType usage,
      String azureAccountId) {
    Objects.requireNonNull(product, "product must not be null");
    Objects.requireNonNull(date, "date must not be null");

    var request =
        given()
            .headers(SECURITY_HEADERS)
            .queryParam("productId", product.getName())
            .queryParam("date", date.toString());
    if (orgId != null) {
      request.queryParam("orgId", orgId);
    }
    if (sla != null) {
      request.queryParam("sla", sla);
    }
    if (usage != null) {
      request.queryParam("usage", usage);
    }
    if (azureAccountId != null) {
      request.queryParam("azureAccountId", azureAccountId);
    }
    return request.when().get(AZURE_USAGE_CONTEXT_ENDPOINT);
  }

  private List<com.redhat.swatch.contract.test.model.Contract> getContracts(
      Map<String, ?> queryParams) {
    return given()
        .headers(SECURITY_HEADERS)
        .queryParams(queryParams)
        .when()
        .get(CONTRACTS_ENDPOINT)
        .then()
        .statusCode(HttpStatus.SC_OK)
        .extract()
        .as(new TypeRef<>() {});
  }
}
