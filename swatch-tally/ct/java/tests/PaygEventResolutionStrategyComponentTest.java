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

import static com.redhat.swatch.component.tests.utils.Topics.SWATCH_SERVICE_INSTANCE_INGRESS;

import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.AwaitilityUtils;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.candlepin.subscriptions.json.Event;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class PaygEventResolutionStrategyComponentTest extends BaseTallyComponentTest {

  @AfterEach
  void resetFlags() {
    unleash.disableEventDrivenTally();
  }

  @Test
  @TestPlanName("payg-resolution-TC001")
  void usageEventIsProducedWhenFlagEnabled() {
    unleash.enableEventDrivenTally();

    kafkaBridge.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, paygEvent());

    logsVerifier.assertContains("Processing usage event for org_id: " + orgId);
  }

  @Test
  @TestPlanName("payg-resolution-TC002")
  void usageEventIsNotProducedWhenFlagDisabled() {
    // flag is disabled by default; no enableEventDrivenTally() call

    kafkaBridge.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, paygEvent());

    // Wait until the event is persisted — proves EventController finished processing it
    AwaitilityUtils.untilIsTrue(() -> countEventsForOrg(orgId) >= 1);

    // Usage event production is synchronous inside EventController, so if no usage event
    // was produced by the time the event hit the DB, it never will be
    logsVerifier.assertDoesNotContain("Processing usage event for org_id: " + orgId);
  }

  private Event paygEvent() {
    OffsetDateTime timestamp = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);
    return helpers.createPaygEventWithTimestamp(
        orgId,
        UUID.randomUUID().toString(),
        timestamp.toString(),
        UUID.randomUUID().toString(),
        2.0f);
  }

  private int countEventsForOrg(String orgId) {
    try (Connection connection = swatchDatabase.getConnection();
        PreparedStatement statement =
            connection.prepareStatement("SELECT COUNT(*) FROM events WHERE org_id = ?")) {
      statement.setString(1, orgId);
      try (ResultSet results = statement.executeQuery()) {
        results.next();
        return results.getInt(1);
      }
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }
}
