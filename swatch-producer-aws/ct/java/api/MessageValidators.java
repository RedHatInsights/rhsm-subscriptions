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

import com.redhat.swatch.component.tests.api.DefaultMessageValidator;
import java.util.function.Predicate;
import org.candlepin.subscriptions.billable.usage.BillableUsage;
import org.candlepin.subscriptions.billable.usage.BillableUsage.Status;
import org.candlepin.subscriptions.billable.usage.BillableUsageAggregate;

public class MessageValidators {

  public static DefaultMessageValidator<BillableUsageAggregate> aggregateMatches(
      String billingAccountId, Status status) {
    return validator(matches(billingAccountId, status));
  }

  public static DefaultMessageValidator<BillableUsageAggregate> aggregateMatches(
      String billingAccountId, Status status, String licenseId) {
    return validator(matches(billingAccountId, status).and(hasLicenseId(licenseId)));
  }

  public static DefaultMessageValidator<BillableUsageAggregate> alwaysMatch() {
    return validator(agg -> true);
  }

  public static DefaultMessageValidator<BillableUsageAggregate> aggregateFailure(
      String billingAccountId, BillableUsage.ErrorCode errorCode) {
    return validator(failure(billingAccountId, errorCode));
  }

  public static DefaultMessageValidator<BillableUsageAggregate> aggregateFailure(
      String billingAccountId, BillableUsage.ErrorCode errorCode, String licenseId) {
    return validator(failure(billingAccountId, errorCode).and(hasLicenseId(licenseId)));
  }

  private static DefaultMessageValidator<BillableUsageAggregate> validator(
      Predicate<BillableUsageAggregate> predicate) {
    return new DefaultMessageValidator<>(predicate, BillableUsageAggregate.class);
  }

  private static Predicate<BillableUsageAggregate> matches(String billingAccountId, Status status) {
    return agg ->
        billingAccountId.equals(agg.getAggregateKey().getBillingAccountId())
            && status.equals(agg.getStatus());
  }

  private static Predicate<BillableUsageAggregate> failure(
      String billingAccountId, BillableUsage.ErrorCode errorCode) {
    return matches(billingAccountId, Status.FAILED)
        .and(agg -> errorCode.equals(agg.getErrorCode()));
  }

  private static Predicate<BillableUsageAggregate> hasLicenseId(String licenseId) {
    return agg -> licenseId.equals(agg.getLicenseId());
  }
}
