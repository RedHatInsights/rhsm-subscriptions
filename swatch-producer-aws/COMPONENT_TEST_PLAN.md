# Introduction

The **swatch-producer-aws** module is a service within the Subscription Watch platform that consumes hourly billable-usage aggregates from Kafka, looks up AWS contract context from **swatch-contracts**, and submits usage to AWS Marketplace via `BatchMeterUsage`. It publishes remittance status to `platform.rhsm-subscriptions.billable-usage.status` and increments `swatch_producer_metered_total` for observability.

This document outlines the test plan for swatch-producer-aws.

**Purpose:** To ensure the swatch-producer-aws service is functional, reliable, and meets all defined requirements for AWS usage remittance.

**Scope:**

* Kafka consumption of AWS billable-usage hourly aggregates
* Contracts API lookup (`awsUsageContext`) and error handling
* AWS Marketplace `BatchMeterUsage` submission
* Remittance status emission and metrics

**Assumptions:**

* The swatch-producer-aws service is deployed in a stable and functional environment
* **swatch-contracts** provides accurate `AwsUsageContext` for subscribed orgs (including `customerAwsAccountId` and, when applicable, license-scoped context)
* Kafka is available for billable-usage input and status output topics
* Billable-usage hourly aggregates may carry `licenseId` on the aggregate body
* AWS Marketplace and contracts APIs are stubbed via Wiremock in component tests

**Constraints:**

* Testing is limited to the functionality of swatch-producer-aws at a component level
* End-to-end testing in ephemeral or stage environments is out of scope for this test plan

# Test Strategy

This test plan focuses on covering test scenarios for component-level tests utilizing the Java component test framework.

**Testing Strategy:**

Test cases should be testable locally and in deployed environments.

- Billable-usage aggregates can be published directly to the Kafka `billable-usage-hourly-aggregate` topic
- Contracts `awsUsageContext` and AWS `BatchMeterUsage` can be stubbed via Wiremock (`AwsWiremockService`)
- Outcomes can be verified on the `billable-usage.status` topic and, where relevant, on captured AWS request bodies

# Test Cases

## Billing provider filtering

The AWS producer skips billable-usage aggregates for other billing providers and continues
processing valid AWS aggregates.

**producer-aws-provider-filtering-TC001 - Skip Azure and continue processing AWS**

- **Description**: Verify that an Azure aggregate does not reach AWS Marketplace and does not
  prevent a valid AWS aggregate from being processed afterward.
- **Setup**:
  - WireMock returns valid AWS usage contexts for both aggregate billing accounts
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce an Azure aggregate followed by a valid AWS aggregate using the same Kafka key
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status` for the AWS billing account
  - Verify exactly one `BatchMeterUsage` request was sent
- **Expected Result**:
  - The Azure aggregate is not sent to AWS Marketplace
  - The AWS aggregate succeeds and reaches AWS Marketplace

## Customer identification on BatchMeterUsage

Usage records always use `CustomerAWSAccountId` from `AwsUsageContext.customerAwsAccountId`. Covered by component tests in `CustomerAwsAccountIdComponentTest`.

**producer-aws-customer-id-TC001 - Use CustomerAWSAccountId on BatchMeterUsage**

- **Description**: Verify that usage records sent to AWS use `CustomerAWSAccountId` from `AwsUsageContext.customerAwsAccountId`.
- **Setup**:
  - WireMock returns `awsUsageContext` with distinct `customerId` and `customerAwsAccountId`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate to Kafka
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status`
  - Inspect captured `BatchMeterUsage` request in Wiremock
- **Expected Result**:
  - `UsageRecords[0].CustomerAWSAccountId` matches `customerAwsAccountId` from context
  - `CustomerIdentifier` is absent from the usage record
  - `ProductCode` is still sent on the request

## Usage quantity on BatchMeterUsage

The `Quantity` submitted to AWS Marketplace must equal the aggregate `totalValue` so the reported billing data is accurate. 

**producer-aws-usage-quantity-TC001 - BatchMeterUsage Quantity matches aggregate totalValue**

- **Description**: Verify that the `Quantity` on the `BatchMeterUsage` usage record equals the aggregate `totalValue` for a successfully processed AWS billable-usage aggregate.
- **Setup**:
  - WireMock returns a valid `awsUsageContext`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate with a known `totalValue` to Kafka
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status`
  - Inspect captured `BatchMeterUsage` request in Wiremock
- **Expected Result**:
  - Remittance status is `SUCCEEDED`
  - `UsageRecords[0].Quantity` equals the aggregate `totalValue`

## LicenseArn on BatchMeterUsage

**producer-aws-license-TC001 - Omit LicenseArn when feature flag is off**

- **Description**: Verify that with `use-license` disabled (default), usage records do not include `LicenseArn` even if the aggregate carries `licenseId`.
- **Setup**:
  - Unleash toggle `swatch.swatch-producer-aws.use-license` is off
  - Produce an AWS billable-usage aggregate **with** `licenseId` set on the aggregate body
  - WireMock returns a valid `awsUsageContext`
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status`
  - Inspect captured `BatchMeterUsage` request
- **Expected Result**:
  - `UsageRecords[0].LicenseArn` is absent / null
  - `ProductCode` is still present on the request
  - Contracts `awsUsageContext` lookup does **not** include `licenseId`
  - Remittance status is `SUCCEEDED`

**producer-aws-license-TC002 - Set LicenseArn when feature flag is on and licenseId is present**

- **Description**: Verify that with `use-license` enabled and aggregate `licenseId` present, `BatchMeterUsage` includes matching `LicenseArn`.
- **Setup**:
  - Unleash toggle `swatch.swatch-producer-aws.use-license` is enabled
  - Aggregate body includes `licenseId` (e.g. `arn:aws:license-manager:...:license:swatch-test-license`)
  - WireMock stubs `getAwsUsageContext` successfully (with optional `licenseId` query param)
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status`
  - Inspect captured `BatchMeterUsage` request and status payload
- **Expected Result**:
  - `UsageRecords[0].LicenseArn` equals the aggregate `licenseId`
  - `ProductCode` is absent from the request (license-based metering)
  - Status message / aggregate on `billable-usage.status` carries the same `licenseId`
  - Remittance status is `SUCCEEDED`

**producer-aws-license-TC003 - Omit LicenseArn when flag is on but licenseId is missing**

- **Description**: Verify that with `use-license` enabled but aggregate `licenseId` null/absent, the producer meters without LicenseArn (legacy shape), logs a warning, and still succeeds.
- **Setup**:
  - Unleash toggle `swatch.swatch-producer-aws.use-license` is enabled
  - Aggregate has **no** `licenseId`
  - WireMock returns a valid `awsUsageContext`
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status`
  - Inspect captured `BatchMeterUsage` request
- **Expected Result**:
  - Remittance status is `SUCCEEDED`
  - `UsageRecords[0].LicenseArn` is absent / null
  - `ProductCode` is still present
  - Warning logged about missing `licenseId` while `use-license` is on
  - Status may emit with null `licenseId`

**producer-aws-license-TC004 - LicenseArn combined with CustomerAWSAccountId**

- **Description**: Verify `CustomerAWSAccountId` (always set) and `LicenseArn` (when `use-license` is on) can appear together on the usage record.
- **Setup**:
  - `use-license` enabled
  - Aggregate includes `licenseId`
  - WireMock `awsUsageContext` includes `customerAwsAccountId`
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Wait for `SUCCEEDED` on `billable-usage.status`
  - Inspect captured `BatchMeterUsage` request
- **Expected Result**:
  - `UsageRecords[0].CustomerAWSAccountId` matches context
  - `UsageRecords[0].LicenseArn` matches aggregate `licenseId`
  - `CustomerIdentifier` absent
  - `ProductCode` is absent from the request

**producer-aws-license-TC005 - Pass licenseId to getAwsUsageContext when looking up context**

- **Description**: verify the producer requests usage context for the specific license used for billing.
- **Setup**:
  - `use-license` enabled
  - Aggregate includes `licenseId`
  - WireMock can match `getAwsUsageContext` with optional `licenseId` parameter
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Inspect contracts WireMock recorded request for `awsUsageContext`
- **Expected Result**:
  - Contracts lookup includes the aggregate `licenseId` (when the API contract requires/accepts it)
  - Successful remittance uses that context
  - If no contract matches the licenseId, behavior matches contracts error handling (404 / existing classification - see usage-context section)

**producer-aws-license-TC006 - Status emission includes licenseId on success path**

- **Description**: Verify remittance status messages carry the `licenseId` used for metering after a successful AWS remittance (`emitStatus` success path).
- **Setup**:
  - `use-license` enabled
  - Aggregate includes `licenseId`
  - WireMock stubs successful `getAwsUsageContext` and successful AWS `BatchMeterUsage`
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Read `billable-usage.status` payload
- **Expected Result**:
  - Status is successful and the status aggregate includes the metering `licenseId`

**producer-aws-license-TC007 - Status emission includes licenseId on failure path**

- **Description**: Verify remittance status messages still carry `licenseId` when remittance fails after `licenseId` was known (`emitStatus` failure path).
- **Setup**:
  - `use-license` enabled
  - Aggregate includes `licenseId`
  - WireMock stubs a contracts or AWS failure that still emits status (e.g. contracts `awsUsageContext` 404)
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Read `billable-usage.status` payload
- **Expected Result**:
  - Status is `FAILED` with the applicable error code
  - Status aggregate still includes `licenseId`

**producer-aws-license-TC008 - InvalidLicenseException emits FAILED with marketplace_invalid_license**

- **Description**: Verify that when AWS `BatchMeterUsage` returns HTTP 400 `InvalidLicenseException`, remittance status is `FAILED` with `marketplace_invalid_license` and the request is not retried.
- **Setup**:
  - `use-license` enabled
  - Aggregate includes `licenseId`
  - WireMock returns a valid `awsUsageContext`
  - WireMock `BatchMeterUsage` stub returns HTTP 400 with `InvalidLicenseException`
- **Action**:
  - Produce the aggregate to Kafka
- **Verification**:
  - Wait for `FAILED` on `billable-usage.status` with error code `marketplace_invalid_license` and the same `licenseId`
  - Inspect captured `BatchMeterUsage` requests
- **Expected Result**:
  - Remittance status is `FAILED` with `marketplace_invalid_license`
  - Status aggregate still includes `licenseId`
  - `UsageRecords[0].LicenseArn` matches the aggregate `licenseId`
  - AWS Marketplace was called exactly once

## AWS usage context error handling

Contracts `awsUsageContext` lookup failures and remittance error classification. Covered by component tests in `AwsUsageContextComponentTest`.

**producer-aws-usage-context-TC001 - Classify recently terminated subscription**

- **Description**: Verify that when swatch-contracts returns 404 with `CONTRACTS1005`, remittance status is `SUBSCRIPTION_TERMINATED` (not `SUBSCRIPTION_NOT_FOUND`).
- **Setup**:
  - WireMock returns `awsUsageContext` 404 with an `Error` body containing `CONTRACTS1005`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate to Kafka
- **Verification**:
  - Wait for `FAILED` on `billable-usage.status` with error code `SUBSCRIPTION_TERMINATED`
  - No `BatchMeterUsage` call is sent to AWS
- **Expected Result**:
  - Remittance status is `FAILED` with `SUBSCRIPTION_TERMINATED`
  - AWS Marketplace is not called

## BatchMeterUsage non-Success response handling

**producer-aws-batch-meter-usage-TC001 - CustomerNotSubscribed emits FAILED**

- **Description**: Verify that when AWS `BatchMeterUsage` returns `UsageRecordResult.Status=CustomerNotSubscribed`, remittance status is `FAILED` with `marketplace_customer_not_subscribed` (not `SUCCEEDED`).
- **Setup**:
  - WireMock returns a valid `awsUsageContext`
  - WireMock `BatchMeterUsage` stub returns `Status=CustomerNotSubscribed`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate to Kafka
- **Verification**:
  - Wait for `FAILED` on `billable-usage.status` with error code `marketplace_customer_not_subscribed`
  - Inspect captured `BatchMeterUsage` request in WireMock
- **Expected Result**:
  - Remittance status is `FAILED` with `marketplace_customer_not_subscribed`
  - AWS Marketplace was called

**producer-aws-batch-meter-usage-TC002 - DuplicateRecord emits FAILED**

- **Description**: Verify that when AWS `BatchMeterUsage` returns `UsageRecordResult.Status=DuplicateRecord`, remittance status is `FAILED` with `marketplace_duplicate_record` (not `SUCCEEDED`).
- **Setup**:
  - WireMock returns a valid `awsUsageContext`
  - WireMock `BatchMeterUsage` stub returns `Status=DuplicateRecord`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate to Kafka
- **Verification**:
  - Wait for `FAILED` on `billable-usage.status` with error code `marketplace_duplicate_record`
  - Inspect captured `BatchMeterUsage` request in WireMock
- **Expected Result**:
  - Remittance status is `FAILED` with `marketplace_duplicate_record`
  - AWS Marketplace was called

**producer-aws-batch-meter-usage-TC003 - Unrecognized status emits FAILED with unknown**

- **Description**: Verify that when AWS `BatchMeterUsage` returns a `UsageRecordResult.Status` the SDK does not recognize (`UnknownToSdkVersion`), remittance status is `FAILED` with `unknown`.
- **Setup**:
  - WireMock returns a valid `awsUsageContext`
  - WireMock `BatchMeterUsage` stub returns a `Status` that is not `Success`, `CustomerNotSubscribed`, or `DuplicateRecord`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate to Kafka
- **Verification**:
  - Wait for `FAILED` on `billable-usage.status` with error code `unknown`
- **Expected Result**:
  - Remittance status is `FAILED` with `unknown`
  - AWS Marketplace was called

**producer-aws-batch-meter-usage-TC004 - ThrottlingException emits FAILED**

- **Description**: Verify that when AWS `BatchMeterUsage` returns HTTP 429 / `ThrottlingException`, remittance status is `FAILED` with `marketplace_rate_limit` (not `SUCCEEDED`).
- **Setup**:
  - WireMock returns a valid `awsUsageContext`
  - WireMock `BatchMeterUsage` stub returns HTTP 429 with `ThrottlingException`
  - Kafka topics for billable-usage hourly aggregate and status are available
- **Action**:
  - Produce a valid AWS billable-usage aggregate to Kafka
- **Verification**:
  - Wait for `FAILED` on `billable-usage.status` with error code `marketplace_rate_limit`
- **Expected Result**:
  - Remittance status is `FAILED` with `marketplace_rate_limit`
  - AWS Marketplace was called
