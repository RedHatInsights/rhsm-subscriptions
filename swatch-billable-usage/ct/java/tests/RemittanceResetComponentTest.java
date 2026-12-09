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

import static domain.BillingProvider.AWS;
import static domain.Product.RHEL_PAYG_ADDON;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.redhat.swatch.component.tests.api.TestPlanName;
import domain.RemittanceStatus;
import io.restassured.response.Response;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.apache.http.HttpStatus;
import org.candlepin.subscriptions.billable.usage.BillableUsage;
import org.junit.jupiter.api.Test;

public class RemittanceResetComponentTest extends BaseBillableUsageComponentTest {
  private static final double REMITTANCE_VALUE = 25.0;

  @Test
  @TestPlanName("billable-usage-remittance-reset-TC001")
  void shouldResetRemittanceByBillingAccountId() {
    // Given: A pending remittance exists for the billing account
    givenPendingRemittanceExists();

    // When: Remittances are reset for the billing account
    Response response = whenResetIsRequested(null, billingAccountId);

    // Then: The API succeeds and the account remittance is reset
    thenResponseIs(response, HttpStatus.SC_OK);
    thenAccountRemittedUsageEquals(0.0);
  }

  @Test
  @TestPlanName("billable-usage-remittance-reset-TC002")
  void shouldResetRemittanceByOrgId() {
    // Given: A pending remittance exists for the organization
    givenPendingRemittanceExists();

    // When: Remittances are reset for the organization
    Response response = whenResetIsRequested(orgId, null);

    // Then: The API succeeds and the organization remittance is reset
    thenResponseIs(response, HttpStatus.SC_OK);
    thenAccountRemittedUsageEquals(0.0);
  }

  @Test
  @TestPlanName("billable-usage-remittance-reset-TC003")
  void shouldRejectResetWithOrgIdAndBillingAccountId() {
    // Given: A pending remittance exists for the organization and account
    givenPendingRemittanceExists();

    // When: Remittances are reset with both selectors
    Response response = whenResetIsRequested(orgId, billingAccountId);

    // Then: The API rejects the request without changing the remittance
    thenResponseIs(response, HttpStatus.SC_BAD_REQUEST);
    thenAccountRemittedUsageEquals(REMITTANCE_VALUE);
  }

  private void givenPendingRemittanceExists() {
    givenFirstRemittanceWithStatus(
        RHEL_PAYG_ADDON,
        RHEL_PAYG_ADDON.getMetric(VCPUS),
        AWS,
        REMITTANCE_VALUE,
        billingAccountId,
        BillableUsage.Status.PENDING,
        null,
        RemittanceStatus.PENDING);
    thenAccountRemittedUsageEquals(RHEL_PAYG_ADDON, VCPUS, REMITTANCE_VALUE);
  }

  private Response whenResetIsRequested(String orgId, String billingAccountId) {
    return service.resetBillableUsageRemittance(
        RHEL_PAYG_ADDON.getName(),
        OffsetDateTime.now(ZoneOffset.UTC).minusDays(5),
        OffsetDateTime.now(ZoneOffset.UTC).plusDays(5),
        orgId,
        billingAccountId);
  }

  private void thenResponseIs(Response response, int expectedStatus) {
    assertEquals(
        expectedStatus,
        response.getStatusCode(),
        "Unexpected response body: " + response.getBody().asString());
  }

  private void thenAccountRemittedUsageEquals(double expectedRemittedValue) {
    thenAccountRemittedUsageEquals(RHEL_PAYG_ADDON, VCPUS, expectedRemittedValue);
  }
}
