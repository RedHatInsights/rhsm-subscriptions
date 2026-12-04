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

import static api.AzureTestHelper.createUsageAggregate;
import static com.redhat.swatch.component.tests.utils.Topics.BILLABLE_USAGE_STATUS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import api.AzureWiremockService;
import api.MessageValidators;
import com.redhat.swatch.component.tests.api.ComponentTest;
import com.redhat.swatch.component.tests.api.KafkaBridge;
import com.redhat.swatch.component.tests.api.KafkaBridgeService;
import com.redhat.swatch.component.tests.api.Quarkus;
import com.redhat.swatch.component.tests.api.SwatchService;
import com.redhat.swatch.component.tests.api.Wiremock;
import com.redhat.swatch.component.tests.utils.RandomUtils;
import domain.Product;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.regex.Pattern;
import org.candlepin.subscriptions.billable.usage.BillableUsage.ErrorCode;
import org.candlepin.subscriptions.billable.usage.BillableUsage.Status;
import org.candlepin.subscriptions.billable.usage.BillableUsageAggregate;
import org.junit.jupiter.api.BeforeEach;

@ComponentTest(name = "swatch-producer-azure")
public class BaseAzureComponentTest {

  @KafkaBridge
  static KafkaBridgeService kafkaBridge =
      new KafkaBridgeService().subscribeToTopic(BILLABLE_USAGE_STATUS);

  @Wiremock static AzureWiremockService wiremock = new AzureWiremockService();

  @Quarkus(service = "swatch-producer-azure")
  static SwatchService service = new SwatchService();

  protected String orgId;
  protected String billingAccountId;
  protected String azureResourceId;

  @BeforeEach
  void setUp() {
    orgId = RandomUtils.generateRandom();
    billingAccountId = RandomUtils.generateRandom();
    azureResourceId = RandomUtils.generateRandom();
  }

  protected BillableUsageAggregate givenAzureUsage() {
    var product = Product.RHEL_FOR_X86_ELS_PAYG_ADDON;
    return createUsageAggregate(
        product.getName(), billingAccountId, product.getFirstMetric().getId(), 2.0, orgId);
  }

  /**
   * Number of requests a retried producer operation is expected to make: the initial request plus
   * the configured retry count. The default mirrors swatch-producer-azure's application.properties;
   * register the property on the service (or via service configuration) when a deployment overrides
   * it.
   */
  protected int expectedRequestsAfterRetries(String retryCountProperty) {
    var retries = Integer.parseInt(service.getProperty(retryCountProperty, "3"));
    return retries + 1;
  }

  /**
   * A snapshot timestamp safely outside the Azure usage window: the configured window plus one hour
   * guarantees the timestamp is before the consumer's cutoff (start of the current hour minus the
   * window) regardless of the current minute. The default mirrors swatch-producer-azure's
   * application.properties.
   */
  protected OffsetDateTime snapshotOutsideAzureUsageWindow() {
    var usageWindow =
        parseConfiguredDuration(service.getProperty("AZURE_MARKETPLACE_USAGE_WINDOW", "96h"));
    return OffsetDateTime.now(ZoneOffset.UTC).minus(usageWindow).minusHours(1);
  }

  private static final Pattern SIMPLE_DURATION =
      Pattern.compile("([+-]?\\d+)(ms|[smhd])?", Pattern.CASE_INSENSITIVE);

  /**
   * Parses a duration the way the producer's Quarkus configuration converts it: a bare number is
   * seconds, an integer with a unit suffix (ms, s, m, h, d) uses that unit, and anything else is
   * parsed as an ISO-8601 duration.
   */
  private static Duration parseConfiguredDuration(String value) {
    var matcher = SIMPLE_DURATION.matcher(value.trim());
    if (matcher.matches()) {
      var amount = Long.parseLong(matcher.group(1));
      var unit = matcher.group(2) == null ? "" : matcher.group(2).toLowerCase(Locale.ROOT);
      switch (unit) {
        case "ms":
          return Duration.ofMillis(amount);
        case "m":
          return Duration.ofMinutes(amount);
        case "h":
          return Duration.ofHours(amount);
        case "d":
          return Duration.ofDays(amount);
        case "s":
        case "":
          return Duration.ofSeconds(amount);
        default:
          throw new IllegalArgumentException("Invalid duration: " + value);
      }
    }
    return Duration.parse(value.trim());
  }

  protected BillableUsageAggregate assertStatus(
      BillableUsageAggregate usage, Status expectedStatus, ErrorCode expectedErrorCode) {
    var status =
        kafkaBridge.waitForKafkaMessage(
            BILLABLE_USAGE_STATUS, MessageValidators.aggregateMatches(usage.getAggregateId()));
    assertEquals(expectedStatus, status.getStatus());
    assertEquals(expectedErrorCode, status.getErrorCode());
    return status;
  }
}
