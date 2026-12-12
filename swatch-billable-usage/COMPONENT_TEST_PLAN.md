# Introduction

The **swatch-billable-usage** service is a core billing component within the Subscription Watch (SWATCH) platform. It consumes tally summaries, applies contract coverage and billing factors, maintains remittance records to prevent double-billing, emits billable usage events to Kafka, aggregates usage into hourly windows, and processes marketplace status feedback.

This document defines the **component-level test plan** for `swatch-billable-usage`.

**Purpose:** Ensure `swatch-billable-usage` is functionally correct, reliable, and meets billing requirements at the component boundary, independently of full end-to-end marketplace submission.

**Scope:**

- Tally summary ingestion and PAYG eligibility filtering
- Billable usage calculation (contract coverage, billing factor, remittance delta)
- ACM managed vs self-managed metric split (`vCPUs` / `vCPUs-self-managed`)
- Contract coverage integration with `swatch-contracts` (mocked in component tests)
- Remittance persistence and lifecycle (`billable_usage_remittance` table)
- Kafka message production and consumption (`tally`, `billable-usage`, `billable-usage-hourly-aggregate`, `billable-usage.status`)
- Kafka Streams hourly aggregation
- Internal Admin API operations (query, reset, flush, delete, purge, reconcile)
- Remittance purge task processing

**Out of scope:**

- Unit tests (covered in service unit test suites; not tracked in this plan)
- End-to-end marketplace API submission (covered by `swatch-producer-aws`, `swatch-producer-azure`, and IQE integration tests)
- `swatch-tally` tally computation logic
- `swatch-contracts` contract creation and sync logic (covered by `swatch-contracts/COMPONENT_TEST_PLAN.md`)
- Stage/prod long-run heartbeat tests
- Performance, load, and chaos testing

**Assumptions:**

- `swatch-billable-usage` is deployed with access to the shared `rhsm-subscriptions` PostgreSQL database
- Kafka topics are available and configured for the deployment environment
- `swatch-contracts` REST API is mockable in component tests
- Product configuration (`swatch-product-configuration`) is stable for reference products used in tests
- ACM supports separate managed and self-managed usage metrics for AWS and Azure billing. The scenarios below use a one-to-one conversion between usage and billable units.

**Constraints:**

- This plan documents component-level test cases only
- Scenarios with full unit test coverage are excluded; IQE and partial-coverage scenarios are retained
- Component tests validate the service in isolation with mocked external dependencies
- Tests must be runnable locally and in ephemeral OpenShift environments

---

# Test Strategy

**Test approach:**

- **Risk-based prioritization** — focus on billing calculation correctness, double-billing prevention, and contract coverage handling
- **Automated component tests** with mocked external dependencies and message injection
- **Verification via multiple channels** — Kafka topic assertions, internal REST API queries, and direct database inspection where needed

# Test Cases

## Tally Summary Ingestion

**billable-usage-tally-ingestion-TC001 - Process a valid hourly PAYG tally summary for Azure**

- **Description:** Verify Azure billing provider tally snapshots are processed identically to AWS.  
- **Setup:**  
  - Mock contracts API: contract coverage stub for Azure product  
  - Prepare `TallySummary` with `billing_provider=azure`
- **Action:**  
  - Publish tally summary to Kafka topic
- **Verification:**  
  - Consume from `billable-usage` topic  
  - Query remittance by tally ID
- **Expected Result:**  
  - Billable usage emitted with `billing_provider=azure`  
  - Remittance record created

**billable-usage-tally-ingestion-TC002 - Ignore TOTAL hardware measurement duplicates**

- **Description:** Verify TOTAL hardware measurement types are filtered to prevent duplicate billing.  
- **Setup:**  
  - Prepare tally snapshot with both regular and TOTAL hardware measurement types
- **Action:**  
  - Publish to tally topic
- **Verification:**  
  - Only non-TOTAL measurements produce billable usage
- **Expected Result:**  
  - One billable usage per non-TOTAL measurement

**billable-usage-tally-ingestion-TC003 - Map one tally summary to multiple billable usages**

- **Description:** Verify a single tally summary with multiple metrics produces multiple billable usage records.  
- **Setup:**  
  - Prepare ROSA tally with both `Cores` and `Instance-hours` measurements
- **Action:**  
  - Publish to tally topic
- **Verification:**  
  - Two messages on `billable-usage` topic  
  - Two remittance records (one per tally snapshot/metric)
- **Expected Result:**  
  - Each metric billed independently with correct billing factor

**billable-usage-tally-ingestion-TC004 - Reject invalid snapshot date without service crash**

- **Description:** Verify malformed `snapshot_date` values do not crash the consumer; subsequent valid messages are processed.  
- **Setup:**  
  - Publish tally with invalid `snapshot_date` (e.g. `"testerday"`)  
  - Then publish valid tally summaries
- **Action:**  
  - Publish invalid then valid messages
- **Verification:**  
  - Service pod does not restart  
  - Valid tallies produce remittances
- **Expected Result:**  
  - Invalid message ignored; valid messages processed normally

---

## Billable Usage Calculation

**billable-usage-billing-calculation-TC001 - No new remittance when current_total decreases**

- **Description:** Verify a lower `current_total` than already remitted does not create a new remittance.  
- **Setup:**  
  - Existing remittance with `remitted_pending_value` = 10  
  - New tally with `current_total` = 6
- **Action:**  
  - Publish new tally summary
- **Verification:**  
  - Only one remittance record exists  
  - Original remittance unchanged
- **Expected Result:**  
  - No new remittance created

**billable-usage-billing-calculation-TC002 - Exclude failed remittances from total remitted calculation**

- **Description:** Verify failed remittances are not counted when computing already-remitted usage.  
- **Setup:**  
  - First remittance: value 10, status `failed`  
  - Second tally: `current_total` = 6
- **Action:**  
  - Publish second tally after failed first remittance
- **Verification:**  
  - New remittance created with value 6  
  - Two remittance rows total (one failed, one pending)
- **Expected Result:**  
  - Failed remittance excluded from already-remitted total

**billable-usage-billing-calculation-TC003 - Update snapshot_date to remittance date on output**

- **Description:** Verify outgoing `BillableUsage.snapshotDate` is set to remittance timestamp for marketplace window compliance.  
- **Setup:**  
  - Publish tally with historical snapshot date
- **Action:**  
  - Consume Kafka message
- **Verification:**  
  - `snapshotDate` on emitted message matches remittance creation time (not original tally date)
- **Expected Result:**  
  - Timestamp adjusted to meet marketplace billing window requirements

---

## Contract Coverage

Java component tests in `ContractCoverageComponentTest` (`swatch-billable-usage/ct`); each test uses `@TestPlanName("billable-usage-contract-coverage-TC00N")`. Contract API responses are stubbed via Wiremock (`ContractsWiremockService`).

**billable-usage-contract-coverage-TC001 - Skip processing when contract-enabled product has no contract**

- **Description:** Verify contract-enabled products without a contract record are not billed.  
- **Setup:**  
  - Product: `rosa` (contract-enabled)  
  - No contract mock response
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Account remittance API returns `remittedValue = 0`  
  - No tally remittance row created  
  - No Kafka message emitted
- **Expected Result:**  
  - Processing skipped when contract is missing; no billable usage produced

**billable-usage-contract-coverage-TC002 - Contract fully covers usage (zero remittance)**

- **Description:** Verify when contract value ≥ current_total, remittance value is 0 and prepaid usage is booked as `COVERED`.  
- **Setup:**  
  - ROSA contract with metric value 10  
  - Tally `current_total` = 4
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Remittance API returns overage `remittedValue` = 0  
  - Monthly remittance includes `COVERED` sum = 4
- **Expected Result:**  
  - Applicable usage floored at zero; COVERED remittance records prepaid consumption

**billable-usage-contract-coverage-TC003 - Contract partially covers usage**

- **Description:** Verify only usage above contract amount is remitted and prepaid capacity is booked as `COVERED`.  
- **Setup:**  
  - ROSA contract metric value = 3 (billable units)  
  - Tally `current_total` = 4 Instance-hours
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Remittance `remitted_pending_value` = 1 (delta after contract conversion)  
  - Monthly `COVERED` sum = 3
- **Expected Result:**  
  - Contract subtracted before remittance delta calculation; COVERED records absorbed capacity

**billable-usage-contract-coverage-TC004 - Contract with no metrics still allows billing**

- **Description:** Verify a contract record without metric dimensions does not block billing.  
- **Setup:**  
  - Mock contracts API response with empty metrics array  
  - Tally with usage value = 4
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Remittance created with full usage value
- **Expected Result:**  
  - Contract coverage total = 0

**billable-usage-contract-coverage-TC005 - Create GRATIS remittance without Kafka emission**

- **Description:** Verify gratis contract coverage creates remittance with `gratis` status but no Kafka message.  
- **Setup:**  
  - Contract starting in current month  
  - Product: `ansible-aap-managed`
- **Action:**  
  - Publish tally in contract start month
- **Verification:**  
  - Remittance status = `gratis`  
  - No message on `billable-usage` topic
- **Expected Result:**  
  - No billable usage message emitted for gratis remittance

**billable-usage-contract-coverage-TC006 - GRATIS not applied in month after contract start**

- **Description:** Verify gratis treatment only applies in the contract start month.  
- **Setup:**  
  - Contract starting in month N  
  - Tally in month N+1
- **Action:**  
  - Publish tally for next month
- **Verification:**  
  - Remittance status = `pending` (not gratis)  
  - Kafka message emitted
- **Expected Result:**  
  - Gratis treatment does not apply after contract start month

**billable-usage-contract-coverage-TC007 - Resolve AWS dimension as contract metric ID**

- **Description:** Verify AWS billing provider uses the configured AWS dimension (not the SWATCH metric ID) for contract lookup.  
- **Setup:**  
  - Mock contracts API expects contract query with AWS dimension, not SWATCH metric ID
- **Action:**  
  - Publish AWS tally for ROSA Cores
- **Verification:**  
  - Mock contracts API received correct metric ID in contract API call
- **Expected Result:**  
  - Provider-specific dimension mapping applied

**billable-usage-contract-coverage-TC008 - Handle contracts API unavailable**

- **Description:** Verify transient contracts API failure does not create billable remittance or emit usage.  
- **Setup:**  
  - Mock contracts API returns HTTP 500 for contract endpoint  
  - Contract-enabled product
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Account remittance API returns `remittedValue = 0`  
  - No tally remittance row created  
  - No Kafka message emitted  
  - Contract service error logged
- **Expected Result:**  
  - Contract lookup failure prevents billable remittance and billing

**billable-usage-contract-coverage-TC009 - Multi-contract coverage fully covers usage**

- **Description:** Verify summed capacities across contracts with `licenseId` still suppress remittance when usage is within total coverage.  
- **Setup:**  
  - Two ROSA contracts with licenseIds; combined coverage = 6 Instance-hours  
  - Tally `current_total` = 5
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Account remittance `remittedValue` = 0
- **Expected Result:**  
  - Prepaid coverage math unchanged (sum of capacities)

**billable-usage-contract-coverage-TC010 - Overage remittance stamps newest licenseId**

- **Description:** Verify PAYG overage selects the newest agreement licenseId and stamps remittance + BillableUsage.  
- **Setup:**  
  - Two ROSA contracts (coverage 2+2), different start dates and licenseIds  
  - Tally `current_total` = 5 (overage 1)
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - One remittance with `remitted_pending_value` = 1 and selected (newest) `licenseId`  
  - One Kafka BillableUsage with same `licenseId` and value 1
- **Expected Result:**  
  - Single overage remittance allocated to newest agreement

**billable-usage-contract-coverage-TC011 - Mixed licensed and unlicensed contracts**

- **Description:** Verify coverage sums all contracts; overage licenseId comes only from licensed set.  
- **Setup:**  
  - Older licensed contract (coverage 2) + newer unlicensed contract (coverage 2)  
  - Tally `current_total` = 5 (overage 1)
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Remittance pending value = 1 with licensed agreement's `licenseId`  
  - Kafka BillableUsage carries the same `licenseId`
- **Expected Result:**  
  - Mixed set: coverage includes both; selection ignores null licenseId

**billable-usage-contract-coverage-TC012 - Mixed gratis-eligible and established agreements**

- **Description:** Verify multiple contracts with `licenseId` still require every active agreement to be gratis-eligible; if any established (non-gratis) agreement exists, overage is billed to the newest `licenseId`.  
- **Setup:**  
  - Product: `ansible-aap-managed` (gratis-enabled metric)  
  - Established agreement at month start (00:00 UTC) + mid-month agreement (newer `licenseId`); combined coverage = 2  
  - Tally `current_total` = 3 (overage 1) in start month
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Remittance status = `pending`, value = 1, `licenseId` = mid-month agreement  
  - Kafka BillableUsage emitted with same `licenseId`
- **Expected Result:**  
  - Newest agreement does not make the period gratis by itself; one established agreement disqualifies gratis

**billable-usage-contract-coverage-TC013 - All agreements gratis-eligible**

- **Description:** Verify when every active agreement starts after month start, overage remittance is `gratis` and stamps the newest `licenseId` (no Kafka emission).  
- **Setup:**  
  - Product: `ansible-aap-managed`  
  - Two mid-month agreements with different start dates/licenseIds; combined coverage = 2  
  - Tally `current_total` = 3 (overage 1) in start month
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - Remittance status = `gratis`, value = 1, `licenseId` = newest agreement  
  - No message on `billable-usage` topic
- **Expected Result:**  
  - All-agreements gratis rule unchanged; selected overage `licenseId` still recorded on remittance

**billable-usage-contract-coverage-TC014 - Same startDate uses lexicographic licenseId tie-break**

- **Description:** Verify when two licensed agreements share the same `startDate`, overage uses the lexicographically smaller `licenseId` regardless of contracts API order.  
- **Setup:**  
  - Two ROSA contracts with identical start/end dates (coverage 2+2)  
  - Larger `licenseId` listed first, smaller second  
  - Tally `current_total` = 5 (overage 1)
- **Action:**  
  - Publish tally summary
- **Verification:**  
  - One remittance with `remitted_pending_value` = 1 and smaller `licenseId`  
  - One Kafka BillableUsage with the same smaller `licenseId` and value 1
- **Expected Result:**  
  - Deterministic overage allocation when start dates tie (lexicographically smaller wins)

**billable-usage-contract-coverage-TC015 - Monthly account remittance splits by licenseId**

- **Description:** Verify aggregated `accountRemittances` returns one **remitted** row per `licenseId` while the monthly remitted total across rows is unchanged when a second licensed contract is introduced before a follow-up tally in the same accumulation period.  
- **Setup:**  
  - One ROSA contract (`licenseA`) with coverage = 2 Instance-hours
- **Action:**  
  - Publish first tally summary with `current_total` = 3 (overage 1 on `licenseA`)  
  - Add a second ROSA contract (`licenseB`, newer agreement; combined coverage with `licenseA` = 4 Instance-hours)  
  - Publish second tally summary with `current_total` = 6 in the same accumulation period (additional overage 1 on `licenseB`)
- **Verification:**  
  - Monthly remitted `accountRemittances` returns one row for `licenseA` with `remittedValue` = 1 after the first tally  
  - Monthly remitted `accountRemittances` returns two rows (one per `licenseId`) after the second tally  
  - Each remitted row has `remittedValue` = 1 for its license  
  - Sum of monthly remitted `remittedValue` = 2
- **Expected Result:**  
  - Per-license monthly attribution without changing the total remitted amount

**billable-usage-contract-coverage-TC016 - Monthly account remittance exposes COVERED status**

- **Description:** Verify that when prepaid contract capacity fully covers usage, the monthly remittance API returns a row with `remittanceStatus=covered` for the consumed prepaid capacity.
- **Setup:**
  - ROSA contract with Instance-hours coverage 10 and a known `licenseId`
  - Tally `current_total` = 4
- **Action:**
  - Publish tally summary
- **Verification:**
  - Monthly `accountRemittances` includes a row with `remittanceStatus=covered`, `remittedValue=4`, and the contract `licenseId`
  - Remitted remittance sum is 0
- **Expected Result:**
  - `COVERED` status is visible via the admin remittance API

**billable-usage-contract-coverage-TC017 - COVERED remittance grows while usage stays prepaid**

- **Description:** Verify successive tallies under stable prepaid coverage raise the `COVERED` remittance total and never emit overage.
- **Setup:**
  - ROSA Instance-hours coverage 100 with a known `licenseId`
- **Action:**
  - Publish tally `current_total=40`, then `current_total=90`
- **Verification:**
  - After first tally: `COVERED` = 40, overage = 0
  - After second tally: `COVERED` = 90, overage = 0
- **Expected Result:**
  - COVERED remittance tracks month-to-date prepaid usage without marketplace publish

---

## ACM Managed vs Self-Managed Dimensions

These scenarios verify that contract coverage applies independently to managed and self-managed ACM usage and uses the billing provider's corresponding dimension. Marketplace submission is covered separately in the producer test plans.

**billable-usage-acm-metric-split-TC001 - AWS contract covers managed usage only**

- **Description:** Verify that a contract covering managed usage still permits billing for self-managed usage when that metric has no coverage.
- **Setup:**
  - ACM product with AWS billing
  - One contract covering 10 units of managed usage, with no self-managed coverage
  - Eligible hourly tally with managed usage of 15 units and self-managed usage of 8 units
- **Action:**
  - Publish the tally summary
- **Verification:**
  - Managed remittance and emitted billable usage are 5 units (15 − 10)
  - Self-managed remittance and emitted billable usage are 8 units
- **Expected Result:**
  - Only managed usage receives contract coverage; self-managed usage is billed in full

**billable-usage-acm-metric-split-TC002 - AWS contract covers each metric independently**

- **Description:** Verify that unused contract coverage for one metric cannot cover overage on another metric.
- **Setup:**
  - ACM product with AWS billing
  - One contract covering 10 units of managed usage and 20 units of self-managed usage
  - Eligible hourly tally with managed usage of 12 units and self-managed usage of 15 units
- **Action:**
  - Publish the tally summary
- **Verification:**
  - Managed remittance and emitted billable usage are 2 units (12 − 10)
  - Self-managed remittance total is zero, with no new self-managed remittance
- **Expected Result:**
  - Unused self-managed coverage does not absorb managed overage

**billable-usage-acm-metric-split-TC003 - Azure contract coverage uses the Azure billing dimension**

- **Description:** Verify that Azure usage receives coverage from the corresponding Azure contract dimension.
- **Setup:**
  - ACM product with Azure billing and distinct AWS and Azure managed billing dimensions
  - One contract covering 16 units on the Azure managed dimension, with no self-managed coverage
  - Eligible hourly tally with managed usage of 20 units and self-managed usage of 9 units
- **Action:**
  - Publish the tally summary
- **Verification:**
  - Managed remittance and emitted billable usage are 4 units (20 − 16), with Azure as the billing provider
  - Self-managed remittance and emitted billable usage are 9 units, with Azure as the billing provider
- **Expected Result:**
  - Azure managed coverage reduces managed usage; self-managed usage is billed in full

---

## Contract Adjustment Remittance

**billable-usage-contract-adjustment-TC001 - Remove contract mid-month**

- **Description:** Verify removing a contract mid-month does not change remittance already recorded; additional usage after contract restore applies the adjustment formula.
- **Setup:**
  - Wiremock returns ROSA contract with equal Cores and Instance-hours coverage (6 billable units per metric)
  - Billing account ID generated for the test
- **Action:**
  - Phase 1: Publish tally increment 100 → verify initial remittance per metric
  - Phase 2: Stub no contract; re-tally with zero increment
  - Phase 3: Restore contract; publish second increment (month total 200)
- **Verification:**
  - Phase 2 remittance unchanged from phase 1
  - Phase 3 remittance usage is increased
- **Expected Result:**
  - Cores: initial 76, final 176; Instance-hours: initial 94, final 194

**billable-usage-contract-adjustment-TC002 - Add contract mid-month**

- **Description:** Verify adding a second contract mid-month keeps remittance at the first contract value until usage exceeds combined coverage.
- **Setup:**
  - Wiremock returns ROSA contract with coverage 10 billable units per metric
  - Billing account ID generated for the test
- **Action:**
  - Phase 1: Publish tally increment 100 → verify initial remittance
  - Phase 2: Stub two contracts (10 + 100 coverage); re-tally with zero increment
  - Phase 3: Publish second increment (month total 200)
  - Phase 4: Publish large third increment (month total 501)
- **Verification:**
  - Phases 2 and 3 remittance unchanged from phase 1
  - Phase 4 remittance matches combined-contract adjustment formula
- **Expected Result:**
  - Cores: initial 60, final 64; Instance-hours: initial 90, final 391

**billable-usage-contract-adjustment-TC003 - Empty-metric newest contract remits only post-switch overage**

- **Description:** When month-to-date usage was fully covered and the contracts API later returns only a newer contract with **empty metrics** (capacity 0), prior covered usage is not remitted again. Only the post-switch overage is remitted under the new `licenseId`.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: prepaid license, coverage 1000 billable units
  - Phase 2 stub: only `license-new` with empty metrics
- **Action:**
  - Phase 1: Publish tally `current_total=100` → overage remittance 0, `COVERED` 100
  - Phase 2: Stub only the empty-metric new license
  - Phase 3: Publish increment 5 with `current_total=105`
- **Verification:**
  - Remittance equals **5** under `license-new`
  - Prior covered month-to-date (**100**) is not remitted
- **Expected Result:**
  - No full-month to date catch-up; only post-switch overage under the new license

**billable-usage-contract-adjustment-TC004 - Restored coverage books COVERED again after overage**

- **Description:** Same as TC003 through the empty-metric overage, then a later contract restores prepaid capacity. Further month-to-date growth under that coverage is booked as `COVERED`; prior overage remittance is unchanged.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: prepaid license, coverage 1000 billable units
  - Phase 2 stub: only `license-new` with empty metrics
  - Phase 3 stub: `license-restored` with coverage 1000 billable units
- **Action:**
  - Phase 1: Publish tally `current_total=100` → overage 0, `COVERED` 100
  - Phase 2: Stub only the empty-metric new license
  - Phase 3: Publish increment 5 with `current_total=105` → overage **5** under `license-new`
  - Phase 4: Stub restored coverage contract; publish increment 15 with `current_total=120`
- **Verification:**
  - After phase 3: overage **5** under `license-new`; `COVERED` sum remains **100**
  - After phase 4: overage still **5**; `COVERED` sum is **115** (`min(120, coverage) − remitted`)
- **Expected Result:**
  - Restored live coverage books additional `COVERED` without rewriting prior overage

**billable-usage-contract-adjustment-TC005 - Prior overage then empty metrics remits only delta**

- **Description:** After overage was remitted under prepaid coverage, an empty-metric contract remits only usage above the existing COVERED remittance, not the full month-to-date.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: prepaid license, coverage 50
  - Phase 2 stub: only `license-new` with empty metrics
- **Action:**
  - Phase 1: Publish tally `current_total=80` → `COVERED` 50, overage 30
  - Phase 2: Stub empty-metric license; publish `current_total=95`
- **Verification:**
  - Additional overage **15** under `license-new`
  - `COVERED` sum remains **50**
  - Total overage remittance **45**
- **Expected Result:**
  - Prepaid 50 is not republished; only the delta above COVERED is remitted

**billable-usage-contract-adjustment-TC006 - Smaller replacement covers growth under new live capacity**

- **Description:** When a smaller contract replaces a larger one, previously covered usage is not remitted (no catch-up). Further month-to-date growth that still fits under the new live coverage is booked as additional `COVERED` (not marketplace overage).
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: prepaid license, coverage 100
  - Phase 2 stub: `license-new`, coverage 40
- **Action:**
  - Phase 1: Publish tally `current_total=80` → `COVERED` 80, overage 0
  - Phase 2: Stub smaller coverage; re-tally at `current_total=80`
  - Phase 3: Publish `current_total=90`
- **Verification:**
  - After phase 2: overage still **0**; `COVERED` remains **80**
  - After phase 3: overage still **0**; `COVERED` total **90** (delta **10** under `license-new`)
- **Expected Result:**
  - Prior `COVERED` is under the prepaid license; live contracts use `license-new` only (disjoint license sets), so live capacity stacks on the historical watermark and absorbs growth up to 40 without remittance

**billable-usage-contract-adjustment-TC007 - Post empty-metric catch-up remits only new overage**

- **Description:** After an empty-metric switch remitted a small overage above COVERED, the next tally remits only the new month-to-date growth.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: prepaid license, coverage 1000
  - Phase 2 stub: only `license-new` with empty metrics
- **Action:**
  - Phase 1: Publish tally `current_total=80` → `COVERED` 80
  - Phase 2: Stub empty-metric license; publish `current_total=85` → overage 5
  - Phase 3: Publish `current_total=100`
- **Verification:**
  - After phase 2: overage **5** under `license-new`
  - After phase 3: total overage **20**; additional send **15**
  - `COVERED` sum remains **80**
- **Expected Result:**
  - Later tallies look like normal increments; prepaid stays in COVERED remittances

**billable-usage-contract-adjustment-TC008 - Empty metrics with unchanged usage remits nothing**

- **Description:** An empty-metric contract with no new consumption does not publish; restoring coverage later still remits nothing when usage is unchanged.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: prepaid license, coverage 100
  - Phase 2 stub: only `license-new` with empty metrics
  - Phase 3 stub: `license-restored`, coverage 100
- **Action:**
  - Phase 1: Publish tally `current_total=80` → `COVERED` 80
  - Phase 2: Stub empty-metric license; re-tally at `current_total=80`
  - Phase 3: Stub restored coverage; re-tally at `current_total=80`
- **Verification:**
  - After phases 2 and 3: overage **0**; `COVERED` remains **80**
- **Expected Result:**
  - No catch-up when usage is unchanged under empty metrics or restored coverage

**billable-usage-contract-adjustment-TC009 - Contracts API error leaves no COVERED remittance**

- **Description:** A failed coverage call skips the tally with no COVERED remittance; a later empty-metric success remits full month-to-date.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: contracts API returns 500
  - Phase 2 stub: only `license-new` with empty metrics
- **Action:**
  - Phase 1: Publish tally `current_total=40` → skip
  - Phase 2: Stub empty-metric license; publish `current_total=80`
- **Verification:**
  - After phase 1: overage **0**; no COVERED remittance
  - After phase 2: overage **80** under `license-new`
- **Expected Result:**
  - No COVERED remittance is invented for usage never confirmed as covered

**billable-usage-contract-adjustment-TC010 - Failed overage retry keeps COVERED**

- **Description:** A FAILED overage remittance is excluded from already-remitted and retried; COVERED remittances are not published with that retry.
- **Setup:**
  - ROSA Instance-hours only
  - Prepaid license, coverage 50
- **Action:**
  - Phase 1: Publish tally `current_total=80` → `COVERED` 50, overage 30
  - Phase 2: Mark overage remittance FAILED via status topic
  - Phase 3: Re-tally at `current_total=80`
- **Verification:**
  - After phase 3: another overage emit of **30**
  - `COVERED` sum remains **50**
- **Expected Result:**
  - Overage is retried once; COVERED remittances stay unchanged

**billable-usage-contract-adjustment-TC011 - Two concurrent contracts book COVERED then overage**

- **Description:** Two active contracts (licenses A=40 and Z=30, combined live coverage 70) book prepaid usage as `COVERED` under the newest license Z, then remit only usage above the combined capacity on Z.
- **Setup:**
  - ROSA Instance-hours only
  - Two contracts returned on every tally: `license-a` coverage 40 (older start), `license-z` coverage 30 (newer start)
- **Action:**
  - Phase 1: Publish tally `current_total=55`
  - Phase 2: Publish tally `current_total=90`
- **Verification:**
  - After phase 1: overage **0**; `COVERED` **55** on `license-z`
  - After phase 2: overage **20** on `license-z`; `COVERED` watermark **70**
- **Expected Result:**
  - Live coverage is the sum of both contracts; remittance and COVERED rows stamp newest `licenseId`

**billable-usage-contract-adjustment-TC012 - Coverage gap then replacement prepaid absorbs growth**

- **Description:** After prepaid usage is COVERED, a mid-month gap with no contract skips the tally (gap growth is never remitted). A later replacement prepaid license stacks on the COVERED watermark and books further prepaid growth; only usage above the stacked floor is remitted.
- **Setup:**
  - ROSA Instance-hours only
  - Phase 1 stub: `license-a` coverage 100
  - Phase 2 stub: no contracts
  - Phase 3 stub: `license-y` coverage 40
- **Action:**
  - Phase 1: Publish tally `current_total=80` → `COVERED` 80
  - Phase 2: Stub no contract; publish `current_total=90` → skip
  - Phase 3: Stub `license-y`; publish `current_total=100`
  - Phase 4: Publish `current_total=150`
- **Verification:**
  - After phase 2: overage still **0**; `COVERED` remains **80**
  - After phase 3: overage **0**; `COVERED` **100** (delta **20** under stacked floor 120)
  - After phase 4: overage **30** on `license-y`; `COVERED` watermark **120**
- **Expected Result:**
  - Gap usage is never remitted; replacement live capacity stacks on prior COVERED

**billable-usage-contract-adjustment-TC013 - Coverage gap usage is not remitted next month**

- **Description:** Gap usage skipped when no contract exists in October is never remitted. A prepaid contract that starts in November bills only that month's usage against November coverage.
- **Setup:**
  - ROSA Instance-hours only
  - October stub: `license-a` coverage 100 (active for early-October snapshots only via stub replacement)
  - Mid-October stub: no contracts
  - November stub: `license-y` coverage 40
- **Action:**
  - October 9 snapshot: `current_total=80` under `license-a`
  - October 12 snapshot: `current_total=90` with no contract → skip
  - November 1 snapshot: `current_total=50` under `license-y`
- **Verification:**
  - October accumulation: `COVERED` **80**, overage **0**
  - November accumulation: `COVERED` **40**, overage **10** on `license-y`
- **Expected Result:**
  - The October gap increment (+10) never appears as remittance in either month

**billable-usage-contract-adjustment-TC014 - Late tally uses contract active on snapshot date**

- **Description:** When a tally arrives after a contract has ended, coverage still uses contracts valid for the tally `snapshotDate`. Usage for a date while `license-a` was active is COVERED even if a later license exists for later dates.
- **Setup:**
  - ROSA Instance-hours only
  - Stub returns both: `license-a` Oct 1–10 coverage 100, and `license-y` Oct 13–29 coverage 40
- **Action:**
  - Publish tally with `snapshotDate` on Oct 9 and `current_total=80`
- **Verification:**
  - Overage **0**; `COVERED` **80** on `license-a`
- **Expected Result:**
  - Contract validity follows snapshot date, not message arrival time

**billable-usage-contract-adjustment-TC015 - Monthly covered usage is retained when one of two contracts expires**

- **Description:** Contract validity is evaluated at the tally snapshot date. When one of two overlapping contracts expires, its previously booked `COVERED` usage still counts toward the month's total, but only the active contract can cover additional usage.
- **Setup:**
  - ROSA Instance-hours only; all snapshots fall in the same UTC billing month.
  - The contracts start together, but `license-a` (capacity 40) ends before `license-b` (capacity 30). The stub returns both contracts throughout the test.
- **Action:**
  - Phase 1: Publish a tally with `current_total=55` while both contracts are active.
  - Phase 2: Publish a tally with `current_total=70` at `license-a`'s exclusive end.
  - Phase 3: Publish a tally with `current_total=85` while only `license-b` is active.
- **Verification:**
  - After phase 1: overage **0**; `COVERED` **55** (earlier-ending `license-a`: 40, `license-b`: 15).
  - After phase 2: overage **0**; `COVERED` **70** (`license-a`: 40 unchanged, `license-b`: 30 after using its remaining 15).
  - After phase 3: total overage **15**, attributed to `license-b`; `COVERED` remains **70**.
- **Expected Result:**
  - Expiration does not make previously covered usage billable again. Once the active contract runs out of capacity, only the uncovered increment is remitted.

---

## Hourly Aggregation (Kafka Streams)

**billable-usage-aggregation-TC001 - Aggregate multiple tallies into single hourly message**

- **Description:** Verify multiple billable usage events in the same hour/org/account/metric are summed in one aggregate.  
- **Setup:**  
  - Publish 3 tally snapshots with incremental `current_total` (10, 16, 23)
- **Action:**  
  - Trigger flush: `POST /internal/rpc/topics/flush`
- **Verification:**  
  - One message on `billable-usage-hourly-aggregate`  
  - `totalValue` = sum of individual billable values
- **Expected Result:**  
  - Hourly rollup for marketplace producers

**billable-usage-aggregation-TC002 - Keep latest non-null licenseId on hourly aggregate**

- **Description:** Verify hourly aggregation carries `licenseId` on the aggregate body and keeps the latest non-null value when multiple BillableUsage messages share the same key.  
- **Setup:**  
  - Publish three BillableUsage messages for the same org/product/metric/billingAccountId with values 1, 2, 3 and licenseIds A, null, B  
- **Action:**  
  - Trigger flush: `POST /internal/rpc/topics/flush`
- **Verification:**  
  - One message on `billable-usage-hourly-aggregate`  
  - `licenseId` = B (latest non-null)  
  - `totalValue` = 6  
  - Aggregate key dimensions unchanged (no licenseId on key)
- **Expected Result:**  
  - Latest non-null license wins; null does not create a separate aggregate

**billable-usage-aggregation-TC003 - Retain prior licenseId when later usage is null**

- **Description:** Verify a later BillableUsage with null `licenseId` does not clear a previously set aggregate license.  
- **Setup:**  
  - Publish BillableUsage with licenseId A, then another for the same key with null licenseId  
- **Action:**  
  - Trigger flush: `POST /internal/rpc/topics/flush`
- **Verification:**  
  - One hourly aggregate with `licenseId` = A and summed `totalValue`
- **Expected Result:**  
  - Legacy/null license messages do not wipe the license already carried on the aggregate

---

## Status Consumer (marketplace feedback)

**billable-usage-status-TC001 - Align remittance licenses to status aggregate licenseId**

- **Description:** Verify when a status aggregate carries a non-null `licenseId`, all referenced remittance rows are updated to that final metering license (even if they previously had a different or null license).  
- **Setup:**  
  - Create two pending remittances for the **same** org/billingAccountId (same hourly aggregate key)  
  - Stamp them with licenseIds A then B via successive tallies as contracts change  
- **Action:**  
  - Publish `billable-usage.status` aggregate referencing both remittance UUIDs with `status=SUCCEEDED` and `licenseId=B`  
- **Verification:**  
  - Both remittances reach `SUCCEEDED`  
  - Both remittances have `licenseId=B`  
- **Expected Result:**  
  - Remittance records match the license actually used for AWS metering

**billable-usage-status-TC002 - Null status licenseId clears remittance license**

- **Description:** Verify a status update with null `licenseId` updates status/billedOn and sets remittance `license_id` to null (same value as the metering status payload).  
- **Setup:**  
  - Create a pending remittance stamped with licenseId A  
- **Action:**  
  - Publish status aggregate with `status=SUCCEEDED` and null `licenseId`  
- **Verification:**  
  - Remittance status = `SUCCEEDED`  
  - Remittance `licenseId` is null  
- **Expected Result:**  
  - Remittance license always mirrors the status aggregate licenseId

**billable-usage-status-TC003 - Update remittance with SUCCEEDED status**

- **Description:** Verify status consumer marks remittance SUCCEEDED and sets billedOn.  
- **Setup:**  
  - Create a pending remittance (no contract coverage)  
- **Action:**  
  - Publish status aggregate with `status=SUCCEEDED` and billedOn  
- **Verification:**  
  - Remittance status = `SUCCEEDED`  
  - `billedOn` is set near the published timestamp  
  - Database `last_modified` is populated on insert and advances after the status update
- **Expected Result:**  
  - Successful marketplace feedback updates remittance lifecycle fields and the database timestamp

**billable-usage-status-TC004 - Update remittance with FAILED status**

- **Description:** Verify status consumer marks remittance FAILED and sets errorCode.  
- **Setup:**  
  - Create a pending remittance (no contract coverage)  
- **Action:**  
  - Publish status aggregate with `status=FAILED` and `errorCode=SUBSCRIPTION_NOT_FOUND`  
- **Verification:**  
  - Remittance status = `FAILED`  
  - `errorCode` = `SUBSCRIPTION_NOT_FOUND`  
- **Expected Result:**  
  - Failed marketplace feedback updates remittance lifecycle fields

**billable-usage-status-TC005 - Preserve SUCCEEDED remittance when FAILED status arrives**

- **Description:** Verify a later FAILED status does not change a remittance that has already succeeded.  
- **Setup:**  
  - Create a pending target remittance and a separate pending probe remittance (no contract coverage)  
  - Update the target remittance to `SUCCEEDED` with a billedOn timestamp  
- **Action:**  
  - Publish a later status aggregate referencing both remittances with `status=FAILED` and `errorCode=MARKETPLACE_RATE_LIMIT`  
- **Verification:**  
  - Probe remittance reaches `FAILED`, confirming the consumer processed the aggregate  
  - Target remittance remains `SUCCEEDED`  
  - The target's original `billedOn` timestamp remains set  
  - Target `errorCode` remains null  
- **Expected Result:**  
  - A finalized successful remittance is not changed by later failure feedback

**billable-usage-status-TC006 - Preserve FAILED remittance when SUCCEEDED status arrives**

- **Description:** Verify a later SUCCEEDED status does not change a remittance that has already failed.  
- **Setup:**  
  - Create a pending target remittance and a separate pending probe remittance (no contract coverage)  
  - Update the target remittance to `FAILED` with `errorCode=MARKETPLACE_RATE_LIMIT`  
- **Action:**  
  - Publish a later status aggregate referencing both remittances with `status=SUCCEEDED` and billedOn  
- **Verification:**  
  - Probe remittance reaches `SUCCEEDED`, confirming the consumer processed the aggregate  
  - Target remittance remains `FAILED`  
  - Target `errorCode` remains `MARKETPLACE_RATE_LIMIT`  
  - Target `billedOn` remains null  
- **Expected Result:**  
  - A finalized failed remittance is not changed by later success feedback

---

## Negative and Resilience

**billable-usage-negative-TC001 - Service survives null tally message**

- **Description:** Verify null payload to tally topic is silently dropped without crashing the service.  
- **Action:**  
  - Attempt to produce null to tally topic
- **Verification:**  
  - Null message silently dropped by consumer (no billable usage produced)
  - Service healthy after subsequent valid messages
- **Expected Result:**  
  - Invalid tally message does not crash the service

**billable-usage-negative-TC002 - Service survives malformed tally deserialization**

- **Description:** Verify a message that cannot be deserialized as TallySummary does not crash the consumer.  
- **Action:**  
  - Publish malformed message (wrong JSON type)
- **Verification:**  
  - Service remains ready  
  - No billable usage produced for the malformed message (subsequent valid tally processed normally)
- **Expected Result:**  
  - Malformed tally message does not crash the service


## Service Read-only mode

**read-only-TC001 - Feature flag on pauses the tally consumer; flag off resumes it**
- **Description**: Enabling the Unleash read-only feature flag stops the
  `tally-summary` consumer from processing. Disabling the same flag lets that
  consumer process messages again.
- **Setup**:
  - Read-only feature flag is off
  - Confirm a tally summary produces billable usage
- **Action**:
  - Turn the read-only feature flag on and wait for the service to apply it
  - Publish a valid tally summary
  - Confirm billable usage is not produced
  - Turn the read-only feature flag off and wait for the service to apply it
- **Verification**:
  - While the flag is on: no billable usage for the published tally
  - After the flag is off: billable usage appears for the pending tally
- **Expected Result**:
  - The tally consumer pauses when the feature flag is on and resumes when the
    feature flag is off

**read-only-TC002 - Info endpoint exposes read-only feature flag state**
- **Description**: The management info feature-flag view includes
  `swatch.swatch-billable-usage.enable-read-only` reflecting Unleash.
- **Setup**:
  - Enable the Unleash read-only feature flag
- **Action**:
  - GET the management info feature-flags endpoint
- **Verification**:
  - Flag name is present and enabled is true
- **Expected Result**:
  - Operators can confirm the read-only feature flag via the info API

---

## Internal Admin API

**billable-usage-remittance-reset-TC001 - Reset remittance by billing account ID**

- **Description:** Verify the Admin API resets pending remittance values for the
  selected billing account.
- **Setup:**
  - Create a pending RHEL PAYG add-on remittance for a billing account.
- **Action:**
  - Reset remittances by `billing_account_ids` for a date range containing the
    remittance.
- **Verification:**
  - The remittance value for the billing account is 0.
- **Expected Result:**
  - Matching remittances are reset.

**billable-usage-remittance-reset-TC002 - Reset remittance by org ID**

- **Description:** Verify the Admin API resets pending remittance values for
  the selected organization.
- **Setup:**
  - Create a pending RHEL PAYG add-on remittance for an organization.
- **Action:**
  - Reset remittances by `org_ids` for a date range containing the remittance.
- **Verification:**
  - The remittance value for the organization is 0.
- **Expected Result:**
  - Matching remittances are reset.

**billable-usage-remittance-reset-TC003 - Reject reset with both selectors**

- **Description:** Verify the Admin API rejects a reset request that specifies
  both organization and billing account IDs.
- **Setup:**
  - Create a pending RHEL PAYG add-on remittance for an organization and
    billing account.
- **Action:**
  - Request a reset with both `org_ids` and `billing_account_ids`.
- **Verification:**
  - The API returns HTTP 400 and the remittance value is unchanged.
- **Expected Result:**
  - Invalid selector combinations do not modify remittances.
