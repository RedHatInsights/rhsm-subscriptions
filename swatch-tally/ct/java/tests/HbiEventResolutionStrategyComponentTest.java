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
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.redhat.swatch.component.tests.api.TestPlanName;
import com.redhat.swatch.component.tests.utils.AwaitilitySettings;
import com.redhat.swatch.component.tests.utils.AwaitilityUtils;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.candlepin.subscriptions.json.Event;
import org.junit.jupiter.api.Test;

public class HbiEventResolutionStrategyComponentTest extends BaseTallyComponentTest {

  @Test
  @TestPlanName("hbi-resolution-TC001")
  void duplicateHbiEventIsNotPersisted() throws Exception {
    service.createOptInConfig(orgId);

    String instanceId = UUID.randomUUID().toString();
    OffsetDateTime timestamp = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);

    Event hbiEvent = createHbiEvent(orgId, instanceId, timestamp);

    // Send first event and wait for it to be persisted
    kafkaBridge.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, hbiEvent);
    AwaitilityUtils.untilIsTrue(() -> countEventsForInstance(orgId, instanceId) == 1);

    // Send the same event again — same orgId + instanceId + timestamp means same EventKey
    kafkaBridge.produceKafkaMessage(SWATCH_SERVICE_INSTANCE_INGRESS, hbiEvent);

    // Verify count stays at 1 for 5 seconds; if the duplicate were saved it would become 2
    AwaitilitySettings stableSettings =
        AwaitilitySettings.using(Duration.ofMillis(500), Duration.ofSeconds(10))
            .during(Duration.ofSeconds(5))
            .withService(service)
            .timeoutMessage("Duplicate HBI event was persisted — expected count to remain 1");

    AwaitilityUtils.untilIsTrue(
        () -> countEventsForInstance(orgId, instanceId) == 1, stableSettings);

    assertEquals(1, countEventsForInstance(orgId, instanceId));
  }

  private Event createHbiEvent(String orgId, String instanceId, OffsetDateTime timestamp) {
    Event event = new Event();
    event.setEventId(UUID.randomUUID());
    event.setOrgId(orgId);
    event.setInstanceId(instanceId);
    event.setTimestamp(timestamp);
    event.setServiceType("HBI_HOST");
    event.setEventType("snapshot");
    event.setEventSource("HBI");
    return event;
  }

  private int countEventsForInstance(String orgId, String instanceId) {
    try (Connection connection = swatchDatabase.getConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT COUNT(*) FROM events WHERE org_id = ? AND instance_id = ?")) {
      statement.setString(1, orgId);
      statement.setString(2, instanceId);
      try (ResultSet results = statement.executeQuery()) {
        results.next();
        return results.getInt(1);
      }
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }
}
