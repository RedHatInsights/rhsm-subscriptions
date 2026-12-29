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
package com.redhat.swatch.contract.repository;

import com.redhat.swatch.common.model.ServiceLevel;
import com.redhat.swatch.common.model.Usage;
import com.redhat.swatch.contract.model.SlaUsageDefaults;
import java.util.Objects;

/**
 * SLA, usage and billing-account eligibility for a subscription segment, evaluated in memory by the
 * capacity report so a renewal failing it contributes nothing instead of falling back to the
 * original segment. Mirrors the matching query predicates, including resolved SLA/usage defaulting
 * and the SQL LIKE semantics of the billing-account predicate.
 *
 * @see SubscriptionRepository#findSegmentsByCriteria
 */
public record SegmentEligibility(
    ServiceLevel serviceLevel,
    Usage usage,
    BillingProvider billingProvider,
    String billingAccountId,
    boolean resolvedSlaUsageFiltering) {

  public static SegmentEligibility from(DbReportCriteria dbReportCriteria) {
    return new SegmentEligibility(
        dbReportCriteria.getServiceLevel(),
        dbReportCriteria.getUsage(),
        dbReportCriteria.getBillingProvider(),
        dbReportCriteria.getBillingAccountId(),
        dbReportCriteria.isResolvedSlaUsageFiltering());
  }

  /** Returns true when the segment satisfies every eligibility predicate that is set. */
  public boolean matches(SubscriptionEntity subscription) {
    return slaMatches(subscription)
        && usageMatches(subscription)
        && billingProviderMatches(subscription)
        && billingAccountMatches(subscription);
  }

  private boolean slaMatches(SubscriptionEntity subscription) {
    // Mirrors slaEquals: the predicate is only applied for a concrete, non-_ANY service level.
    if (Objects.isNull(serviceLevel) || serviceLevel.equals(ServiceLevel._ANY)) {
      return true;
    }
    if (Objects.isNull(subscription.getOffering())) {
      // The query predicate inner joins the offering, so a segment without one never matches.
      return false;
    }
    var segmentSla = subscription.getOffering().getServiceLevel();
    if ((resolvedSlaUsageFiltering && serviceLevel == SlaUsageDefaults.SERVICE_LEVEL)
        || (!resolvedSlaUsageFiltering && serviceLevel == ServiceLevel.EMPTY)) {
      return Objects.isNull(segmentSla) || serviceLevel.equals(segmentSla);
    }
    return serviceLevel.equals(segmentSla);
  }

  private boolean usageMatches(SubscriptionEntity subscription) {
    // Mirrors usageEquals: the predicate is only applied for a concrete, non-_ANY usage.
    if (Objects.isNull(usage) || usage.equals(Usage._ANY)) {
      return true;
    }
    if (Objects.isNull(subscription.getOffering())) {
      // The query predicate inner joins the offering, so a segment without one never matches.
      return false;
    }
    var segmentUsage = subscription.getOffering().getUsage();
    if ((resolvedSlaUsageFiltering && usage == SlaUsageDefaults.USAGE)
        || (!resolvedSlaUsageFiltering && usage == Usage.EMPTY)) {
      return Objects.isNull(segmentUsage) || usage.equals(segmentUsage);
    }
    return usage.equals(segmentUsage);
  }

  private boolean billingProviderMatches(SubscriptionEntity subscription) {
    // Mirrors billingProviderEquals: the predicate is only applied for a concrete provider.
    if (Objects.isNull(billingProvider) || billingProvider.equals(BillingProvider._ANY)) {
      return true;
    }
    return billingProvider.equals(subscription.getBillingProvider());
  }

  private boolean billingAccountMatches(SubscriptionEntity subscription) {
    // Mirrors billingAccountIdLike: SQL "LIKE criterion || '%'", where the criterion may itself
    // contain the SQL LIKE wildcards % (any sequence) and _ (any single character).
    if (Objects.isNull(billingAccountId) || billingAccountId.equals("_ANY")) {
      return true;
    }
    if (Objects.isNull(subscription.getBillingAccountId())) {
      return false;
    }
    if (billingAccountId.indexOf('%') < 0 && billingAccountId.indexOf('_') < 0) {
      // A criterion without wildcards is a literal prefix match, like the query's LIKE.
      return subscription.getBillingAccountId().startsWith(billingAccountId);
    }
    return likeMatches(subscription.getBillingAccountId(), billingAccountId + "%");
  }

  /**
   * Returns true when the text matches the SQL LIKE pattern, where "%" matches any sequence and "_"
   * any single character. Uses bounded-time dynamic programming instead of a regex, so a
   * wildcard-heavy criterion cannot trigger backtracking blowup: O(text length × pattern length).
   */
  private static boolean likeMatches(String text, String pattern) {
    int n = text.length();
    boolean[] prev = new boolean[n + 1];
    prev[0] = true;
    for (int j = 0; j < pattern.length(); j++) {
      char p = pattern.charAt(j);
      boolean[] cur = new boolean[n + 1];
      if (p == '%') {
        boolean any = false;
        for (int i = 0; i <= n; i++) {
          any = any || prev[i];
          cur[i] = any;
        }
      } else {
        for (int i = 1; i <= n; i++) {
          cur[i] = prev[i - 1] && (p == '_' || p == text.charAt(i - 1));
        }
      }
      prev = cur;
    }
    return prev[n];
  }
}
