# Tally Processing Pipeline

**Functional Area:** Event ingestion, conflict resolution, data transformation, and summary message output

This test plan covers the core tally processing pipeline:
- Events IN from Kafka → Process/Tally → Store Snapshots → Publish Summaries OUT to Kafka

**Related Components:**
- Event normalization and validation
- Conflict resolution logic
- Product tag filtering
- Hypervisor relationship handling
- Snapshot persistence
- Tally summary message publishing

---

# Test Cases

## Tally Conflict Handling

**tally-conflicts-TC001 - Positive metric value updates refresh hourly and daily granularity tally reports**

- **Description**: Verify that hourly tally replaces the existing metric value when a new event with a higher positive value is received for the same instance and timestamp hour, and that the daily rollup reflects the updated value
- **Setup**:
    - Organization is opted in
    - Initial event with metric value 10.0 for a specific instance and hour
    - Hourly tally is performed
- **Action**:
    - Send updated event with metric value 25.0 for same instance and hour
    - Perform hourly tally
- **Verification**:
    - Initial hourly tally sum equals 10.0
    - Updated hourly tally sum equals 25.0
    - Daily tally rollup after the update equals 25.0
    - Hourly and daily tally reports reflect the most recent positive measurement value
- **Expected Result**:
    - Service updates the hourly tally and its daily rollup to reflect the new positive metric value
    - Previous value is replaced, not accumulated into the hourly tally or daily rollup

**tally-conflicts-TC002 - Negative metric value rejection**

- **Description**: Verify that tally ignores updates when a negative metric value is received for the same instance and timestamp hour
- **Setup**:
    - Organization is opted in
    - Initial event with metric value 10.0 for a specific instance and hour
    - Hourly tally is performed
- **Action**:
    - Send event with negative metric value -25.0 for same instance and hour
    - Perform hourly tally
- **Verification**:
    - Initial tally sum equals 10.0
    - Tally sum after negative event still equals 10.0
    - Negative measurement is ignored
- **Expected Result**:
    - Service rejects negative metric values
    - Tally maintains the previous positive value

**tally-conflicts-TC003 - Multiple products same instance**

- **Description**: Verify that tally maintains separate counts for multiple products associated with the same instance ID
- **Setup**:
    - Organization is opted in
    - Events for same instance ID with different products (RHACM, ROSA)
    - Each product has multiple metrics
- **Action**:
    - Send one event per (product, metric) combination for the same instance
    - Perform hourly tally
- **Verification**:
    - Each product shows exactly 1 instance
    - Each product/metric combination has correct tally totals
    - Instance counts are per-product, not global
- **Expected Result**:
    - Service tallies metrics separately per product
    - Same instance can contribute to multiple product tallies

**tally-conflicts-TC004 - Multiple products conflicting events across hours**

- **Description**: Verify that tally deduplicates instances while aggregating metrics for multiple products across different hours
- **Setup**:
    - Organization is opted in
    - Events for same instance with different products in hour 1
    - Additional events for same products in hour 2
- **Action**:
    - Send events for RHACM and ROSA in first hour
    - Perform hourly tally
    - Send events for RHACM and ROSA in second hour
    - Perform hourly tally
- **Verification**:
    - Each product shows 1 unique instance across 2 hours
    - Tally totals are doubled (sum of both hours)
    - Instance count remains 1 per product
- **Expected Result**:
    - Service aggregates metrics across multiple hours
    - Instance deduplication works across time ranges

**tally-conflicts-TC005 - Counter backfill amends hourly totals**

- **Description**: Verify late events for earliest and latest hours in range add to hourly totals without removing intermediate snapshot values
- **Setup**:
    - Product OpenShift-dedicated-metrics, random billing account for events
    - Create 5 hourly events across 7-hour window with value V
- **Action**:
    - Run hourly tally; capture hourly report total for range
    - Add amendment event at oldest hour with distinct instance_id (value v1)
    - Add amendment event at newest hour with distinct instance_id (value v2)
    - Run hourly tally again
- **Verification**:
    - New hourly total = prior total + v1 + v2 (per metric under test)
- **Expected Result**:
    - Counter metric hourly snapshots are amended in-place; no regression on unaffected hours

**tally-conflicts-TC006 - Ansible counter amendments at two timestamps**

- **Description**: Verify two late Instance-hours (counter) events for ansible-aap-managed; one at an early hour and one at the latest hour — each add their value to the hourly report total without clearing intermediate snapshots
- **Setup**:
    - Product ansible-aap-managed, fixed billing account
    - 7-hour report window; baseline hourly total for Instance-hours already established (or start from zero)
- **Action**:
    - Capture baseline hourly Instance-hours total for the window
    - Publish amendment event at hour T-5: distinct instance_id, measurement Instance-hours = A
    - Publish amendment event at current hour: distinct instance_id, measurement Instance-hours = A
    - Run hourly tally again
- **Verification**:
    - New hourly Instance-hours total = prior total + (2 × A)
    - Intermediate hours in the window are not zeroed or removed
- **Expected Result**:
    - Counter amendments accumulate by event value across timestamps; swatch does not require a producer “cluster” or control/managed pair for this behavior

**tally-conflicts-TC007 - Shared instance_id product isolation**

- **Description**: Verify when a PAYG metered cluster and a traditional non-PAYG cloud host share the same instance_id, hourly PAYG tally is unchanged after nightly non-PAYG reconcile, and the non-PAYG host appears only on the expected traditional product with cloud category socket contribution
- **Setup**:
    - Organization is opted in
    - Fixed instance_id / instance_uuid
    - Fixed AWS billing_provider and billing_account_id for PAYG events
    - Step A — PAYG:
        - Publish mock PAYG cluster event for rhel-for-x86-els-payg with that instance_uuid, billing fields above, and a known vCPUs value
        - Run hourly tally for the PAYG product
        - Record PAYG instances report vCPUs for that instance
    - Step B — Non-PAYG:
        - Seed AWS public cloud non-PAYG host (RHEL for x86) with the same instance_id, no marketplace extra facts (aws_billing_products omitted)
        - Run nightly tally
- **Action**:
    - Query PAYG instances report for the PAYG product, filtered by instance_id / display name
    - Query non-PAYG instances/system table for the traditional product and host display name
- **Verification**:
    - PAYG row: vCPUs unchanged from Step A baseline
    - Non-PAYG row: present on expected traditional product only
    - Non-PAYG row: category=cloud, cloud_provider=aws, sockets=1
- **Expected Result**:
    - Shared instance identity does not cross-contaminate PAYG and traditional non-PAYG tally contributions; each product retains its own measurements after reconcile

**tally-conflicts-TC008 - Conflict lookup handles quoted org and instance IDs**

- **Description**: Verify that conflicting PAYG events with quotes in `org_id` and `instance_id` are resolved and tallied through Swatch event ingestion
- **Setup**:
    - Organization is opted in
    - PAYG events use the same quoted organization ID, quoted `instance_id`, timestamp, product, and metric
- **Action**:
    - Publish an initial event with measurement value A
    - Publish a conflicting event with measurement value B
    - Run hourly tally
- **Verification**:
    - Hourly total equals B rather than A + B
- **Expected Result**:
    - The conflict query matches the existing event when `org_id` and `instance_id` contain quotes, and the update is tallied

## Product Tag and Metric Filtering

**tally-product-filter-TC001 - Mixed PAYG and TRADITIONAL tags filtered correctly**

- **Description**: Verify that hourly tally filters out non-PAYG (TRADITIONAL) product tags from events with mixed tags
- **Setup**:
    - Organization is opted in
    - Event with both PAYG tag (rhel-for-x86-els-payg-addon) and TRADITIONAL tag (rhel-for-x86-els-unconverted)
    - Event has vCPUs metric with value 4.0
- **Action**:
    - Send event with mixed product tags to service instance ingress topic
    - Perform hourly tally
- **Verification**:
    - PAYG product (rhel-for-x86-els-payg-addon) has tally sum of 4.0 for vCPUs
    - TRADITIONAL product (rhel-for-x86-els-unconverted) has NO hourly tally data
    - PAYG product appears in instances report with 1 instance
    - TRADITIONAL product has 0 instances in hourly instances report
- **Expected Result**:
    - Only PAYG product tags are processed during hourly tally
    - TRADITIONAL product tags are filtered out and not included in hourly billing

**tally-product-filter-TC002 - Event with only TRADITIONAL tags not tallied hourly**

- **Description**: Verify that events containing only TRADITIONAL product tags are not processed by hourly tally
- **Setup**:
    - Organization is opted in
    - Event with only TRADITIONAL tag (rhel-for-x86-els-unconverted)
    - Event has Sockets metric with value 2.0
- **Action**:
    - Send event with only TRADITIONAL tag
    - Perform hourly tally
- **Verification**:
    - TRADITIONAL product has NO hourly tally data (product_tag cleared to null)
    - TRADITIONAL product has 0 instances in hourly instances report
- **Expected Result**:
    - Events with only TRADITIONAL tags are excluded from hourly processing
    - product_tag field is cleared when no PAYG tags remain

**tally-product-filter-TC003 - Event with only PAYG tags processed normally**

- **Description**: Verify that events containing only PAYG product tags are processed normally without filtering
- **Setup**:
    - Organization is opted in
    - Event with only PAYG tag (rhel-for-x86-els-payg-addon)
    - Event has vCPUs metric with value 4.0
- **Action**:
    - Send event with only PAYG tag
    - Perform hourly tally
- **Verification**:
    - PAYG product has tally sum of 4.0 for vCPUs
    - PAYG product appears in instances report with 1 instance
- **Expected Result**:
    - PAYG-only events are processed normally by hourly tally
    - No filtering occurs when all tags are PAYG-eligible

**tally-product-filter-TC004 - Multiple events with mixed tags filtered correctly**

- **Description**: Verify that multiple events with different tag combinations are all filtered correctly
- **Setup**:
    - Organization is opted in
    - Event 1: Mixed tags (PAYG + TRADITIONAL) with vCPUs value 4.0
    - Event 2: Mixed tags (PAYG + TRADITIONAL) with vCPUs value 2.0, 30 minutes later
    - Event 3: PAYG only with vCPUs value 6.0, 45 minutes later (all in same hour)
- **Action**:
    - Send all three events
    - Perform hourly tally
- **Verification**:
    - PAYG product has tally sum of 6.0 (max value from latest event)
    - TRADITIONAL product has NO hourly tally data
- **Expected Result**:
    - All events have TRADITIONAL tags filtered out
    - PAYG product correctly aggregates using max value per hour
    - TRADITIONAL product excluded from all hourly processing

**tally-product-filter-TC005 - Conflict resolution with mixed PAYG and TRADITIONAL tags**

- **Description**: Verify that conflict resolution correctly handles events with mixed tags, updating PAYG measurements while keeping TRADITIONAL tags filtered out
- **Setup**:
    - Organization is opted in
    - Event 1: Mixed tags (PAYG + TRADITIONAL) with vCPUs value 4.0
    - Perform hourly tally (creates initial snapshot)
    - Event 2: Mixed tags (PAYG + TRADITIONAL) with vCPUs value 8.0 for same instance and hour (conflict)
    - Perform hourly tally again (triggers conflict resolution)
- **Action**:
    - Send first event with mixed tags
    - Perform hourly tally to create initial snapshot
    - Send second conflicting event with mixed tags and higher value
    - Perform hourly tally to trigger conflict resolution
- **Verification**:
    - After first tally: PAYG product has tally sum of 4.0
    - After second tally: PAYG product has tally sum of 8.0 (conflict resolved to higher value)
    - PAYG instance measurements updated to 8.0
    - TRADITIONAL product has 0 instances in both tally runs
- **Expected Result**:
    - Conflict resolution works correctly with filtered PAYG tags
    - PAYG product measurements are updated to the higher value
    - TRADITIONAL tags remain filtered out during conflict resolution
    - Instance data reflects the resolved measurement value

**tally-product-filter-TC006 - Mixed tags with single-metric edge case**

- **Description**: Verify mixed PAYG/TRADITIONAL tag events still process correctly when only PAYG metric data is present.
- **Setup**:
    - Organization is opted in
    - Event with PAYG + TRADITIONAL tags
    - Event includes only vCPUs metric value (no TRADITIONAL metric)
- **Action**:
    - Send mixed-tag single-metric event
    - Perform hourly tally
- **Verification**:
    - PAYG product has expected vCPUs tally
    - PAYG instance is present with expected measurement
    - TRADITIONAL product has 0 instances in hourly instances report
- **Expected Result**:
    - PAYG data is retained and tallied
    - TRADITIONAL tag remains filtered out, even with incomplete metric payload

**tally-product-filter-TC007 - Role-based product tag lookup filters non-PAYG metrics**

- **Description**: Verify that when product tag is derived from role (not explicitly provided), only metrics supported by the PAYG product are tallied and unsupported metrics are filtered out during normalization.
- **Setup**:
    - Organization is opted in
    - Event with NO product tag (empty product tag set)
    - Event with role "moa" which maps to PAYG product "rosa"
    - Event includes BOTH a PAYG-supported metric (Cores) and a TRADITIONAL metric (Sockets)
    - Cores metric value: 8.0
    - Sockets metric value: 2.0
    - Event has AWS billing provider and account ID
- **Action**:
    - Send event with empty product tag, role=moa, and mixed metrics to service instance ingress topic
    - Perform hourly tally
- **Verification**:
    - Product tag "rosa" is derived from role "moa" during event normalization
    - rosa product has tally sum of 8.0 for Cores metric
    - rosa instance appears in hourly instances report with Cores=8.0 and Instance-hours=0.0
    - Sockets metric is filtered out (not supported by rosa)
    - NO RHEL product instances are created (Sockets metric should not trigger RHEL product creation)
- **Expected Result**:
    - Role-based product tag derivation works correctly for PAYG products
    - Only metrics supported by the derived PAYG product are retained after normalization
    - Unsupported metrics (like Sockets for rosa) are filtered out and do not cause incorrect product tallies

**tally-product-filter-TC008 - Metrics filtering drops unknown metrics**

- **Description**: Verify events carrying a metric not defined in product configuration do not appear in hourly tally measurements
- **Setup**:
    - Product rosa, billing account scoped for events
    - Event A: all valid rosa metrics (Cores, Instance-hours) at value 10
    - Event B: valid metrics set at 20, invalid metric at 99
- **Action**:
    - Publish events to service instance ingress
    - Run hourly tally
    - Inspect hourly tally report and instances measurements for billing account
- **Verification**:
    - Valid metrics present with expected values
    - Invalid metric absent from all measurements / snapshots
- **Expected Result**:
    - Product-config-driven metric filtering drops unknown metrics at ingest/normalization

## Hypervisor Handling

**tally-hypervisor-TC001 - RHEL hypervisor without guests appears in instances report**

- **Description**: Verify that a RHEL-based Physical hypervisor with no guests appears on the instance report when the hypervisor itself has RHEL usage data
- **Setup**:
    - Organization is opted in
    - Nightly tally is performed
    - RHEL Physical hypervisor host is inserted with RHEL for x86 buckets but no guests
- **Action**:
    - Perform tally for organization
    - Retrieve instances report for RHEL for x86 product for the day
- **Verification**:
    - Hypervisor's subscription manager ID is in instances report data
    - Instances report includes the hypervisor
    - Hypervisor shows expected socket/core counts from its buckets
- **Expected Result**:
    - RHEL-based Physical hypervisors appear on instance reports based on their own RHEL usage
    - Guest count is irrelevant when the hypervisor itself is running RHEL
    - Hypervisor is treated as a RHEL instance

**tally-hypervisor-TC002 - RHEL Physical hypervisor without guests contributes to daily total**

- **Description**: Verify that a RHEL-based hypervisor with no guests contributes to the daily total socket count based on its own RHEL usage
- **Setup**:
    - Organization with baseline usage (non-zero sockets) for RHEL for x86
    - Nightly tally is performed to establish baseline
    - RHEL hypervisor host is inserted with RHEL for x86 buckets but no guests
- **Action**:
    - Capture initial daily sockets total for RHEL for x86
    - Perform tally for organization
    - Capture new daily sockets total for RHEL for x86
- **Verification**:
    - New sockets total is greater than initial sockets total
    - Difference equals the hypervisor's socket count from its buckets
    - Hypervisor contributed to the total
- **Expected Result**:
    - RHEL-based hypervisors contribute to tally totals based on their own RHEL usage
    - Guest count being 0 does not affect whether the hypervisor contributes to totals
    - Hypervisor usage is aggregated with other RHEL instances

**tally-hypervisor-TC003 - Non-RHEL hypervisor without usage data not in instances report**

- **Description**: Verify that a non-RHEL hypervisor without RHEL usage data does not appear in the RHEL instances report
- **Setup**:
    - Organization with baseline tally data for RHEL for x86
    - Nightly tally is performed
    - Non-RHEL hypervisor host (e.g., ESXi, Hyper-V) is inserted with no guests and no RHEL for x86 buckets
- **Action**:
    - Perform tally for organization
    - Retrieve instances report for RHEL for x86 product for the day
- **Verification**:
    - Hypervisor's subscription manager ID is not in instances report data
    - Instances report does not include the hypervisor
- **Expected Result**:
    - Non-RHEL hypervisors without RHEL buckets are excluded from RHEL instances reports
    - Only hosts with RHEL usage data appear in RHEL reports
    - Hypervisors not running RHEL (ESXi, Hyper-V) do not contribute to RHEL metrics

**tally-hypervisor-TC004 - Non-RHEL hypervisor without usage data does not affect daily total**

- **Description**: Verify that a non-RHEL hypervisor without RHEL usage data does not affect the daily total socket count for RHEL
- **Setup**:
    - Organization with baseline usage (non-zero sockets) for RHEL for x86
    - Nightly tally is performed to establish baseline
    - Non-RHEL hypervisor host (e.g., ESXi, Hyper-V) is inserted with no guests and no RHEL for x86 buckets
- **Action**:
    - Capture initial daily sockets total for RHEL for x86
    - Perform tally for organization
    - Capture new daily sockets total for RHEL for x86
- **Verification**:
    - Initial sockets total equals new sockets total
    - Hypervisor did not contribute to total
- **Expected Result**:
    - Non-RHEL hypervisors without RHEL buckets do not affect RHEL tally totals
    - Only hosts with RHEL buckets contribute to aggregated RHEL metrics
    - Hypervisor platform type does not create RHEL usage where none exists

**tally-hypervisor-TC005 - RHEL hypervisor with guests increases total sockets**

- **Description**: Verify hypervisor with guest mapping increases hypervisor socket totals and hypervisor appears on instance report
- **Setup**:
    - Capture baseline daily tally (all metrics) for RHEL for x86
    - Create hypervisor (1 socket) with 2 guests
- **Action**:
    - Sync nightly tally
    - Query instances report filtering on category hypervisor and by hypervisor display name
- **Verification**:
    - hypervisor_sockets is 2
    - Guest count on hypervisor = 2
    - The Tally sum has increased by 2 sockets
    - That the cloud_sockets and cloud_cores totals are unchanged
- **Expected Result**:
    - Hypervisor topology reflected in tally totals and instances category filter

**tally-hypervisor-TC006 - RHEL hypervisor updates guest mapping**

- **Description**: Verify remapping guest from hypervisor A to hypervisor B updates instances presence
- **Setup**:
    - Hypervisor A + 1 guest (synced, instance present)
    - Hypervisor B with 0 guests (instance not present initially)
- **Action**:
    - Move guest from A to B (update hypervisor mapping)
    - Sync nightly tally
- **Verification**:
    - Hypervisor A no longer in system table as a present instance
    - Hypervisor B present with 1 guest
- **Expected Result**:
    - Guest mapping updates change hypervisor visibility in tally inventory

**tally-hypervisor-TC007 - RHEL hypervisor with overlapping guest SLA appears once in instances**

- **Description**: Verify a hypervisor that inherited multiple guest SLA/usage combinations (multiple primary HYPERVISOR host tally buckets) appears only once in the instances report when SLA and USAGE are wildcarded, for both primary bucket search flag states
- **Setup**:
    - Organization is opted in
    - Feature flag `swatch.swatch-tally.enable-host-tally-bucket-primary-row-searches` is toggled on and off (parameterized)
    - HBI hypervisor host seeded for RHEL for x86
    - Two HBI guests mapped to that hypervisor with overlapping SLA and different usages:
        - Premium + Production
        - Premium + Development/Test
    - Nightly tally run for the organization
- **Action**:
    - GET instances report with category=hypervisor (SLA and usage wildcarded / default \_ANY)
- **Verification**:
    - Hypervisor subscription manager ID appears exactly once
    - Result count is the same with primary bucket searches enabled and disabled
- **Expected Result**:
    - Guest-derived overlapping SLA/usage buckets do not duplicate the hypervisor row when wildcard filters are used
    - Primary-row search behavior matches non-primary for hypervisor category queries

**tally-hypervisor-TC008 - Hypervisor socket count not inflated by guest sockets**

- **Description**: Verify hypervisor socket counts are not inflated. Tests the scenario where multiple ESX hypervisor hosts have virtual guests: the tally report filtered by category=hypervisor should reflect only the sum of the hypervisors' own socket counts, not be inflated by guest VM counts or double-counting
- **Setup**:
    - Organization is opted in
    - 3 ESX hypervisor hosts seeded with sockets 4, 4, and 2 (10 total)
    - 4 virtual guests seeded with their own socket counts, each linked to one of the hypervisors via `virtualHostUuid`
- **Action**:
    - Perform tally for organization
    - Query tally report for RHEL for x86, Sockets metric, category=hypervisor
- **Verification**:
    - Report data is present and non-empty
    - A data point with value 10 exists (sum of hypervisor sockets 4+4+2)
- **Expected Result**:
    - Hypervisor category tally reflects only the hypervisors' own socket counts
    - Guest VM socket counts do not inflate the hypervisor total

**tally-hypervisor-TC009 - Mapped guests do not contribute to virtual category**

- **Description**: Verify virtual guests with known hypervisors do not contribute sockets to the virtual category. For RHEL VDC products, guests mapped to a known hypervisor should not produce their own tally buckets; only unmapped guests contribute to the virtual category
- **Setup**:
    - Organization is opted in
    - 1 ESX hypervisor host seeded with 4 sockets
    - 2 guest hosts seeded, each mapped to the hypervisor via `hypervisorUuid`
- **Action**:
    - Perform tally for organization
    - Query tally report for RHEL for x86, Sockets metric, category=virtual
- **Verification**:
    - Report data is present
    - Sum of virtual category socket values is 0
- **Expected Result**:
    - Guests mapped to a known hypervisor do not contribute sockets to the virtual category

**tally-hypervisor-TC010 - Hypervisor socket count not inflated by mixed SLA/usage guests**

- **Description**: Verify a hypervisor with guests of different SLAs/usages produces multiple tally buckets, each carrying the hypervisor's full socket count. Individual SLA-filtered queries may overlap (e.g. Premium=8, Standard=12, sum=20 > actual total of 12), but the wildcard query (no SLA filter) correctly returns the actual hypervisor socket total because it reads from the \_ANY rows rather than summing per-SLA buckets
- **Setup**:
    - Organization is opted in
    - Hypervisor 1 seeded with 8 sockets (sla/usage blank)
    - Hypervisor 2 seeded with 4 sockets (sla/usage blank)
    - Guests seeded across both hypervisors with varying SLA (Premium, Standard) and usage (Production, Development/Test, blank) combinations
- **Action**:
    - Perform tally for organization
    - Query hypervisor category tally report filtered by sla=Premium
    - Query hypervisor category tally report filtered by sla=Standard
    - Query hypervisor category tally report with no sla filter (wildcard)
- **Verification**:
    - Premium-filtered report's max socket value equals 8 (only hypervisor with Premium guests)
    - Standard-filtered report's max socket value equals 12 (both hypervisors, since each has a Standard guest)
    - Wildcard (no SLA filter) report's max socket value equals 12 (actual combined hypervisor total)
- **Expected Result**:
    - Per-SLA hypervisor queries may overlap and exceed the actual total due to full-socket-count buckets per SLA/usage combination
    - The wildcard (no SLA filter) query correctly reports the true combined hypervisor socket total by reading from \_ANY rows

**tally-hypervisor-TC011 - Hypervisor with a guest that is then moved to another Hypervisor is reflected on the Instance Guests Report**

- **Description**: Verify that a hypervisor with a guest, that is moved to another hypervisor has this reflected on the instances guests report
- **Setup**:
    - Have an organization that has opted in
    - A Hypervisor Host A seeded with 2 sockets
    - A Guest 1 seeded to Host A
    - A Hypervisor Host B seeded with 1 sockets
    - A Tally has been performed for the organization
- **Action**:
    - Moved the guest from Host A to Host B (hypervisor B)
    - Perform tally for organization
- **Verification**:
    - Query instances guest report for Host A
    - Verify that Host A Instance guest report reflects that it has 0 guests
    - Query instances guests report for Host B
    - Verify that Host B Instance guest report reflects that it has 1 guest
- **Expected Result**:
    - Hypervisor guest report reflects the guest moved from Host A to Host B
    - Host A guest report reflects the accurate number of guests, 0
    - Host B guest report reflects the accurate number of guests, 1

**tally-hypervisor-TC012 - Sort hypervisors by number_of_guests ascending and descending**

- **Description**: Verify instances API sorts hypervisor category by number_of_guests asc/desc
- **Setup**:
  - Three hypervisors with 1, 2, and 3 guests
  - Socket/core pairs are 4/32, 2/16, and 1/8 respectively, inversely ordered to guest count
- **Action**:
  - Run nightly tally
  - Query with sort=number_of_guests, dir=asc
  - Query with sort=number_of_guests, dir=desc
- **Verification**:
  - Ascending guest counts are 1, 2, 3
  - Descending guest counts are 3, 2, 1
- **Expected Result**:
  - Hypervisor sort by guest count works on instances report
  
## Data Persistence

**tally-persistence-TC001 - Tally report is idempotent across separate tally runs**

- **Description**: Verify that tally reports remain unchanged when hourly tally is re-run for the same time period
- **Setup**:
    - Organization is opted in
    - Events for yesterday and today are created
    - Initial hourly tally is performed
- **Action**:
    - Capture tally reports for today and yesterday
    - Re-run hourly tally
    - Capture tally reports again
- **Verification**:
    - Today's tally before equals today's tally after
    - Yesterday's tally before equals yesterday's tally after
    - No changes occur on re-tally
- **Expected Result**:
    - Tally reports are idempotent
    - Re-running tally does not modify previously calculated data

**tally-persistence-TC002 - Instance report is idempotent across separate tally runs**

- **Description**: Verify that instance reports remain unchanged when hourly tally is re-run for the same time period
- **Setup**:
    - Organization is opted in
    - Events for yesterday are created
    - Initial hourly tally is performed
- **Action**:
    - Capture instance report's last applied event date for yesterday
    - Re-run hourly tally
    - Capture instance report's last applied event date again
- **Verification**:
    - Last applied event date before re-tally equals date after re-tally
    - Instance data remains stable
- **Expected Result**:
    - Instance reports are idempotent
    - Re-running tally does not modify instance metadata

**tally-persistence-TC003 - Previous-month backfill leaves current month unchanged**

- **Description**: Verify hourly tally over a previous-month range includes late-added events for that month without changing current-month daily totals
- **Setup**:
    - Product OpenShift-dedicated-metrics used for events
    - Capture current-month daily total for metric
    - Capture previous-month daily total for days 1–3 of prior month
    - Create three PAYG events dated in previous month (days 1–3)
- **Action**:
    - Run hourly tally scoped to previous-month range
- **Verification**:
    - Previous-month daily sum increases by 3 (one per event)
    - Current-month daily sum unchanged before vs after
- **Expected Result**:
    - Month-scoped hourly processing backfills historical snapshots without cross-month contamination

---

## Tally Summary Messages (Non-PAYG / Nightly)

### Message Verification

**tally-summary-nonpayg-TC001 - Nightly tally emits daily granularity and no TOTAL measurements**

- **Description**: Verify that nightly tally for traditional non-PAYG products produces summary messages with DAILY granularity and no TOTAL measurements
- **Setup**:
    - Organization is opted in
    - Two physical RHEL hosts in the same default SLA/usage bucket, with 2 and 4 sockets
- **Action**:
    - Trigger nightly tally (snapshots creation)
    - Wait for tally summary Kafka messages on tally topic
    - Read DAILY tally summary from Kafka for sockets measurement
- **Verification**:
    - One tally summary message is received for the shared SLA/usage bucket
    - Messages have DAILY granularity
    - Messages contain expected product (e.g. RHEL for x86) and metric (Sockets)
    - No measurements have hardware type TOTAL
    - All measurements are specific type (PHYSICAL)
- **Expected Result**:
    - Nightly tally produces DAILY granularity summaries for non-PAYG products
    - Messages are published to tally topic
    - Nightly snapshots do not include TOTAL aggregations
    - Only granular measurement types are present

**tally-summary-nonpayg-TC002 - Nightly gauge currentTotal equals value**

- **Description**: Verify gauge metric sockets in DAILY summary has currentTotal equals value (not a cumulative SUM)
- **Setup**:
    - Organization is opted in
    - One physical RHEL host with 2 sockets seeded
- **Action**:
    - Trigger nightly tally
    - Read DAILY tally summary from Kafka for Sockets measurement
- **Verification**:
    - Value is present and non-null
    - currentTotal is present and non-null
    - currentTotal equals value
- **Expected Result**:
    - Sockets measurement should be a point-in-time total, not month-to-date accumulation in currentTotal

**tally-summary-nonpayg-TC003 - Nightly gauge reflects current state not accumulation**

- **Description**: Verify gauge sockets reflects current inventory state when a second host is added, not historical accumulation
- **Setup**:
    - Organization is opted in
    - Capture baseline DAILY summary sockets value (may be 0)
    - Host A: 2 sockets, synced/tallied
    - Host B: 4 sockets, added after first nightly tally
- **Action**:
    - Run nightly tally after Host A; record value / currentTotal
    - Add Host B; run nightly tally again; record value / currentTotal
- **Verification**:
    - After first tally: currentTotal equals value; increase reflects Host A (+2 from prior baseline)
    - After second tally: currentTotal equals value; increase from first tally is +4 (Host B only), not +6 accumulated history
- **Expected Result**:
    - Gauge shows current socket total across hosts, not sum of all prior daily snapshot values

**tally-summary-nonpayg-TC004 - Nightly gauge drops when one host loses product buckets**

- **Description**: Verify nightly daily totals reflect current bucket state when one host no longer contributes RHEL for x86 buckets (decrement mirror of TC003)
- **Setup**:
    - Organization is opted in
    - 3 non-PAYG physical RHEL hosts (mixed amount of sockets each, 12 total)
- **Action**:
    - Run nightly tally
    - Query daily Sockets report (category=physical) and DAILY tally summary for RHEL for x86; record totals
    - Remove all host_tally_buckets for RHEL for x86 on one host (e.g. Host B, 6 sockets)
    - Run nightly tally again
    - Query daily report and DAILY summary again
- **Verification**:
    - Before removal: daily report = 12; summary value and currentTotal both = 12
    - After removal: daily report = 6 (Hosts A + C only)
    - Summary value and currentTotal both = 6; decrease is −6 (removed host only), not a stale 12
    - Instances report meta.count decreases by 1 for the affected host
- **Expected Result**:
    - Nightly gauge totals drop when a host's product buckets are removed; snapshots do not retain the removed host's socket contribution

### Attribute partitioning

**tally-summary-by-attributes-nonpayg-TC001 - Nightly tally summary separates measurements by SLA**

- **Description**: Verify DAILY tally summary messages for traditional non-PAYG product separate measurement values by SLA
- **Setup**:
    - Organization is opted in
    - Host A: Premium SLA, 2 sockets
    - Host B: Standard SLA, 2 sockets
    - Host C: Self-Support SLA, 2 sockets
- **Action**:
    - Run nightly tally
    - Poll DAILY summaries for RHEL for x86
- **Verification**:
    - Snapshots exist for Premium, Standard, Self-Support SLA values
    - Per-SLA sums are each > 0
    - Per-SLA sums add up to unfiltered total for the sockets metric
- **Expected Result**:
    - Nightly tally produces separate DAILY snapshot measurements per SLA attribute value

**tally-summary-by-attributes-nonpayg-TC002 - Nightly tally summary separates measurements by usage**

- **Description**: Verify DAILY tally summary messages for traditional non-PAYG product separate measurement values by usage
- **Setup**:
    - Organization is opted in
    - Host A: Production usage, 4 sockets
    - Host B: Development/Test usage, 4 sockets
    - Host C: Disaster Recovery usage, 4 sockets
- **Action**:
    - Run nightly tally
    - Poll DAILY summaries for RHEL for x86
- **Verification**:
    - Snapshots contain Production, Development/Test, Disaster Recovery usage values
    - Per-usage sums > 0
    - Per-usage sums add up to unfiltered total for the sockets metrics
- **Expected Result**:
    - Nightly tally produces separate DAILY snapshot measurements per usage attribute value

## Tally Summary Messages (PAYG / Hourly)

### Message Verification

**tally-summary-payg-TC001 - Hourly tally emits no daily granularity**

- **Description**: Verify that hourly tally for PAYG products does not produce summary messages with DAILY granularity
- **Setup**:
    - Organization is opted in
    - PAYG metering events for the last 4 hours
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with DAILY granularity
- **Verification**:
    - Expected message count is 0 for DAILY granularity
    - No DAILY messages are found
- **Expected Result**:
    - Hourly tally does not produce DAILY granularity summaries for PAYG products
    - Only HOURLY summaries are emitted

**tally-summary-payg-TC002 - Hourly tally emits hourly granularity with no TOTAL measurements**

- **Description**: Verify that hourly tally for PAYG products produces summary messages with HOURLY granularity and no TOTAL measurements
- **Setup**:
    - Organization is opted in
    - PAYG metering events for the last 4 hours
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with HOURLY granularity
- **Verification**:
    - Exactly 4 summary messages are received (one per hour)
    - Group messages by snapshot_date timestamp to verify each hour is represented
    - All messages have HOURLY granularity
    - No measurements have hardware type "TOTAL"
- **Expected Result**:
    - Hourly tally produces HOURLY granularity summaries
    - One summary per event hour
    - TOTAL measurements are excluded

**tally-summary-payg-TC003 - Counter currentTotal stays within the snapshot month**

- **Description**: Verify an earlier hourly summary includes later snapshots in the same UTC month and excludes snapshots from the following month
- **Setup**:
    - Organization is opted in
    - Two ROSA Instance-hours events in distinct hours of the same month, with values 2 and 3
    - A third ROSA Instance-hours event at 00:00 UTC on the first day of the following month, with value 7
- **Action**:
    - Produce all three events to Kafka and run hourly tally
- **Verification**:
    - Earlier summary value is 2 and currentTotal is 5
    - Later summary value is 3 and currentTotal is 5
    - Following-month summary value and currentTotal are both 7
- **Expected Result**:
    - Hourly counter summaries use only their UTC snapshot month for currentTotal

**tally-summary-payg-TC004 - Late-arriving counter total spans the snapshot month**

- **Description**: Verify a late-arriving hourly event includes existing snapshots before and after its timestamp in currentTotal
- **Setup**:
    - Organization is opted in
    - Two ROSA Instance-hours events on the 15th and 20th of the previous month, with values 2 and 4
- **Action**:
    - Produce both events to Kafka and run hourly tally
    - Produce a third event for the 17th with value 3 and run hourly tally again
- **Verification**:
    - Initial summary for the 20th has value 4 and currentTotal 6
    - Newly emitted summary for the 17th has value 3 and currentTotal 9
- **Expected Result**:
    - A late-arriving hourly counter summary uses the full snapshot month for currentTotal

**tally-summary-payg-TC005 - Non-UTC event uses its UTC snapshot month**

- **Description**: Verify an event whose local date is in the prior month contributes to the monthly total for its UTC instant
- **Setup**:
    - Organization is opted in
    - A ROSA Instance-hours event at 23:30 -04:00 on the last day of the prior local month (03:30 UTC on the first day of the test month), with value 2
    - Another ROSA Instance-hours event on the 20th of the test month in UTC, with value 3
- **Action**:
    - Produce both events to Kafka and run hourly tally
- **Verification**:
    - The offset event produces a snapshot at 03:00 UTC on the first day of the test month
    - Both summaries have currentTotal 5 and their respective values 2 and 3
- **Expected Result**:
    - Hourly counter totals use the UTC snapshot month even when an ingress event carries a different offset

### Attribute partitioning

**tally-summary-by-attributes-payg-TC001 - Hourly tally summary separates measurements by SLA**

- **Description**: Verify HOURLY tally summary messages for PAYG product contain separate measurement values for each SLA level
- **Setup**:
    - Organization is opted in
    - PAYG events created for each SLA type (PREMIUM, STANDARD, SELF_SUPPORT)
    - One event with no SLA
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with HOURLY granularity
- **Verification**:
    - Sum of all per-SLA measurement values equals total minus the no-SLA value
    - Sum of per-SLA values plus no-SLA value equals the total
- **Expected Result**:
    - Hourly tally produces separate snapshot measurements for each SLA attribute value
    - No-SLA measurements are tracked separately from defined SLA values

**tally-summary-by-attributes-payg-TC002 - Hourly tally summary separates measurements by usage**

- **Description**: Verify HOURLY tally summary messages for PAYG product contain separate measurement values for each usage type
- **Setup**:
    - Organization is opted in
    - PAYG events created for each Usage type (PRODUCTION, DEVELOPMENT_TEST, DISASTER_RECOVERY)
    - One event with no Usage
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with HOURLY granularity
- **Verification**:
    - Sum of all per-usage measurement values equals total minus the no-usage value
    - Sum of per-usage values plus no-usage value equals the total
- **Expected Result**:
    - Hourly tally produces separate snapshot measurements for each usage attribute value
    - No-usage measurements are tracked separately from defined usage values

**tally-summary-by-attributes-payg-TC003 - Hourly tally summary separates measurements by billing account ID**

- **Description**: Verify HOURLY tally summary messages for PAYG product contain separate measurement values for each billing account ID
- **Setup**:
    - Organization is opted in
    - Two PAYG events from different instances with different billing account IDs and different metric values
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with HOURLY granularity
- **Verification**:
    - Each billing account ID has its expected measurement value
    - Sum of per-billing-account values equals the total
- **Expected Result**:
    - Hourly tally produces separate snapshot measurements for each billing account ID
    - Per-billing-account measurement values sum to the overall total

**tally-summary-by-attributes-payg-TC004 - Hourly tally summary attributes measurements when a host changes billing account ID**

- **Description**: Verify that when a single PAYG host sends events under different billing account IDs at different times, hourly tally correctly attributes each measurement to the respective billing account
- **Setup**:
    - Organization is opted in
    - Same host sends one event with billing account A at T-2 hours
    - Same host sends another event with billing account B at T-1 hours
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with HOURLY granularity
- **Verification**:
    - Billing account A has the measurement value from the first event (5.0)
    - Billing account B has the measurement value from the second event (8.0)
    - Sum of per-billing-account values equals the total
- **Expected Result**:
    - Hourly tally correctly attributes measurements to the billing account from each event
    - A billing account change on a single instance does not merge or lose measurement values

**tally-summary-by-attributes-payg-TC005 - Hourly tally summary separates measurements by billing provider**

- **Description**: Verify HOURLY tally summary messages for PAYG product contain separate measurement values for each billing provider
- **Setup**:
    - Organization is opted in
    - Two PAYG events from different instances with different billing providers (AWS, Azure) and different metric values
- **Action**:
    - Produce events to Kafka
    - Poll for tally summaries with HOURLY granularity
- **Verification**:
    - Each billing provider has its expected measurement value
    - Sum of per-billing-provider values equals the total
- **Expected Result**:
    - Hourly tally produces separate snapshot measurements for each billing provider attribute value
    - Per-billing-provider measurement values sum to the overall total

## Tally SLA and Usage Defaults

**tally-sla-and-usage-defaults-TC001 - Verify that hosts without SLA/Usage facts default to Premium/Production**

- **Description**: Verify that hosts without SLA/Usage facts default to Premium/Production
- **Setup**:
    - Component test environment with swatch-tally is running
- **Action**:
    - Insert a host without SLA/Usage facts and run a nightly tally
- **Verification**:
    - Tally report with sla=Premium and usage=Production filters returns the host's data
    - Tally report with sla=Standard or usage=Development/Test filters returns no data
- **Expected Result**:
    - Host without SLA/Usage is tallied as Premium/Production

**tally-sla-and-usage-defaults-TC002 - Verify that hosts with explicit SLA/Usage facts use those values (not defaults)**

- **Description**: Verify that hosts with explicit SLA/Usage facts use those values (not defaults)
- **Setup**:
    - Component test environment with swatch-tally is running
- **Action**:
    - Insert a host with Standard SLA and Development/Test Usage and run a nightly tally
- **Verification**:
    - Tally report with sla=Standard and usage=Development/Test filters returns the host's data
    - Tally report with sla=Premium or usage=Production filters returns no data
- **Expected Result**:
    - Host with explicit SLA/Usage is tallied with those values, not defaults

**tally-hourly-sla-usage-defaults-TC001 - Hourly tally defaults to Premium/Production when SLA/Usage not set**

- **Description**: Verify that PAYG events without explicit SLA/Usage default to Premium SLA and Production Usage during hourly tally
- **Setup**:
    - Organization is opted in and feature flag is enabled
    - PAYG event for RHEL for x86 ELS PAYG with metric value 2.0 and NO SLA/Usage specified
- **Action**:
    - Ingest the PAYG event to service instance ingress topic
    - Perform hourly tally for the organization
- **Verification**:
    - Tally report filtered by sla=Premium returns data points with hasData=true
    - Tally report filtered by usage=Production returns data points with hasData=true
    - Tally report filtered by sla=Standard returns no data points with hasData=true
- **Expected Result**:
    - Event without SLA/Usage is tallied as Premium/Production defaults

**tally-hourly-sla-usage-defaults-TC002 - Hourly tally respects explicit SLA/Usage values**

- **Description**: Verify that PAYG events with explicit SLA and Usage values use those values instead of defaults during hourly tally
- **Setup**:
    - Organization is opted in and feature flag is enabled
    - PAYG event for RHEL for x86 ELS PAYG with Standard SLA, Development/Test Usage, and metric value 2.0
- **Action**:
    - Ingest the PAYG event with explicit SLA=Standard and Usage=Development/Test to service instance ingress topic
    - Perform hourly tally for the organization
- **Verification**:
    - Tally report filtered by sla=Standard returns data points with hasData=true
    - Tally report filtered by usage=Development/Test returns data points with hasData=true
    - Tally report filtered by sla=Premium returns no data points with hasData=true
    - Tally report filtered by usage=Production returns no data points with hasData=true
- **Expected Result**:
    - Event with explicit SLA/Usage is tallied with those values, not defaults

## Feature Flag: DISABLE_HOURLY_HOST_UPDATE

**unleash-disable-hourly-host-update-TC001 - DISABLE_HOURLY_HOST_UPDATE flag defaults to false and toggles properly**

- **Description**: Verify the DISABLE_HOURLY_HOST_UPDATE unleash flag defaults to false and can be toggled properly
- **Setup**: Access the Unleash feature flag 'swatch.swatch-tally.disable-hourly-host-update'
- **Action**:
    - Verify default state (flag should be false)
    - Enable the flag (set to true)
    - Disable the flag again (set to false)
- **Verification**:
    - Flag is false by default (host updates enabled)
    - Flag can be enabled to true (host updates disabled)
    - Flag can be toggled back to false (host updates enabled)
- **Expected Result**:
    - Flag defaults to false, can be toggled to true, and back to false as required

**tally-summary-disable-host-update-TC001 - Tally summary correct with DISABLE_HOURLY_HOST_UPDATE flag state**

- **Description**: Verify tally summary produces correct data regardless of DISABLE_HOURLY_HOST_UPDATE flag state (parameterized test: flag disabled and enabled)
- **Setup**: Set DISABLE_HOURLY_HOST_UPDATE flag to either false (enabled) or true (disabled). Publish a PAYG event with specific metric value
- **Action**: Perform hourly tally and poll for tally summaries
- **Verification**:
    - Tally summary contains correct orgId, product ID, metric ID, and granularity
    - Tally measurement value matches the event value
    - SLA, usage, and billing account attributes are preserved correctly
    - Summary data is consistent regardless of flag state
- **Expected Result**:
    - Tally summary data is correct and unaffected by the host update flag state

**tally-summary-disable-host-update-TC002 - Multiple tally summaries correct with flag toggled**

- **Description**: Verify tally summaries for the different hours remain correct when flag is toggled between runs
- **Setup**:
    - Publish event with flag disabled
    - Toggle flag to enabled and publish another event in different hour
- **Action**: Perform hourly tally after each event and poll for tally summaries
- **Verification**:
    - First summary (flag disabled) has correct value and attributes
    - Second summary (flag enabled) has correct value and attributes
    - Both summaries contain correct billing account IDs and billing providers
    - Flag toggling does not corrupt or lose data
- **Expected Result**:
    - Multiple summaries remain correct regardless of flag state changes between runs

**tally-summary-disable-host-update-TC003 - Tally summary aggregation correct with flag enabled**

- **Description**: Verify multiple events for the same hour aggregate correctly when flag is enabled
- **Setup**:
    - Set DISABLE_HOURLY_HOST_UPDATE flag to true
    - Publish 3 events with different instances but same SLA, usage, and billing attributes
- **Action**: Perform hourly tally and poll for tally summaries
- **Verification**:
    - Aggregated summary shows sum of all event values (3 instances × metric value)
    - Single summary message is returned for the aggregated data
    - SLA, usage, and billing account metadata is correct
- **Expected Result**:
    - Multiple events aggregate correctly to a single summary with the sum of all metric values

## Feature Flag: DISABLE_NIGHTLY_TALLY_HOST_UPDATE

**nightly-tally-TC003 - Use existing Swatch host buckets when reconciliation is disabled**

- **Description**: Verify nightly tally uses the existing Swatch host buckets when HBI host reconciliation is disabled, so an update to HBI facts does not alter tally results
- **Setup**:
  - Organization is opted in
  - Insert a physical RHEL host into HBI with two sockets and tally it once to create Swatch host buckets
  - Update the same HBI host to six sockets
  - Clear tally snapshots while preserving the existing Swatch host buckets
- **Action**:
  - Enable the `DISABLE_NIGHTLY_TALLY_HOST_UPDATE` flag
  - Run nightly tally for the organization
- **Verification**:
  - Daily RHEL socket tally remains at two sockets
- **Expected Result**:
  - Tally uses the existing Swatch host buckets and does not incorporate the updated HBI socket count while reconciliation is disabled

## Tally Event Ingestion

**tally-event-ingestion-negative-measurements-TC001 - Verify that negative values are not tallied**
- **Description**: Verify that multiple PAYG events will be processed if there is an event with a negative value
- **Setup**:
  - Organization is opted in 
  - There are two valid PAYG events for RHEL for x86 ELS PAYG 
  - And one event with invalid PAYG for RHEL for x86 ELS PAYG with a negative value
- **Action**:
  - Send the events via the Kafka Bridge to the service instance ingress topic
  - Perform hourly tally for the organization
- **Verification**:
  - The Hourly sum matches the two valid PAYG events
  - The instance does not include the instance of the malformed event
- **Expected Result**:
  - The events with the valid values are the only ones that are processed

**tally-event-ingestion-null-instance-id-TC002 - Verify that only events with a valid instance IDs are tallied**
- **Description**: Verify that only events with a valid instance ID are tallied
- **Setup**:
  - Organization is opted in 
  - There are two valid PAYG events for RHEL for x86 ELS PAYG 
  - And one event that has a null instance ID
- **Action**:
  - Send the events via the Kafka Bridge to the service instance ingress topic
  - Perform hourly tally for the organization
- **Verification**:
  - The Hourly sum matches the two valid PAYG events
  - The instance does not include the instance of the malformed event
- **Expected Result**:
  - The events with the valid instance IDs are the only ones that are processed
  
**tally-event-ingestion-invalid-product-tag-TC003 - Verify that only events with valid product tags are tallied**
- **Description**: Verify that only events with valid product tags are tallied
- **Setup**:
  - Organization is opted in 
  - There are two valid PAYG events for RHEL for x86 ELS PAYG 
  - And one event that has an invalid product tag
- **Action**:
  - Send the events via the Kafka Bridge to the service instance ingress topic
  - Perform hourly tally for the organization
- **Verification**:
  - The Hourly sum matches the two valid PAYG events
  - The instance does not include the instance of the malformed event
- **Expected Result**:
  - The events with the valid product tags are the only ones that are processed

