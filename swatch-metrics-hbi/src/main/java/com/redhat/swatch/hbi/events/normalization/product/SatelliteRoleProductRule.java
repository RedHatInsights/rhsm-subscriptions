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
package com.redhat.swatch.hbi.events.normalization.product;

import com.redhat.swatch.configuration.registry.SubscriptionDefinition;
import com.redhat.swatch.configuration.util.ProductTagLookupParams;
import com.redhat.swatch.hbi.events.normalization.facts.SatelliteFacts;
import com.redhat.swatch.hbi.events.normalization.product.ProductRule.ProductRuleContext;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.Set;

@ApplicationScoped
public class SatelliteRoleProductRule implements ProductRule {

  @Override
  public boolean appliesTo(ProductRuleContext context) {
    String role = context.satelliteFacts().map(SatelliteFacts::getRole).orElse(null);
    return role != null && !role.isEmpty();
  }

  @Override
  public Set<String> getFilteredProductTags(ProductRuleContext context) {
    var lookupParams =
        ProductTagLookupParams.builder()
            .role(context.satelliteFacts().map(SatelliteFacts::getRole).orElse(null))
            .metricIds(context.metricIds())
            .is3rdPartyMigration(context.systemProfileFacts().getIs3rdPartyMigrated())
            .isPaygEligibleProduct(false)
            .build();
    return SubscriptionDefinition.getAllProductTags(lookupParams);
  }
}
