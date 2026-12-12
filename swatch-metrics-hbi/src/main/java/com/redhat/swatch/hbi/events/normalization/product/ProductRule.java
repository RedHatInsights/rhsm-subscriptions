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

import com.redhat.swatch.hbi.events.dtos.hbi.HbiHost;
import com.redhat.swatch.hbi.events.normalization.facts.QpcFacts;
import com.redhat.swatch.hbi.events.normalization.facts.RhsmFacts;
import com.redhat.swatch.hbi.events.normalization.facts.SatelliteFacts;
import com.redhat.swatch.hbi.events.normalization.facts.SystemProfileFacts;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** A source-specific rule for resolving HBI facts to product tags. */
public interface ProductRule {

  boolean appliesTo(ProductRuleContext context);

  Set<String> getFilteredProductTags(ProductRuleContext context);

  record ProductRuleContext(
      SystemProfileFacts systemProfileFacts,
      Optional<RhsmFacts> rhsmFacts,
      Optional<SatelliteFacts> satelliteFacts,
      Optional<QpcFacts> qpcFacts,
      Set<String> metricIds,
      boolean skipRhsmFacts) {

    public ProductRuleContext {
      systemProfileFacts =
          Objects.requireNonNullElseGet(
              systemProfileFacts, () -> new SystemProfileFacts(new HbiHost()));
      rhsmFacts = Objects.requireNonNullElse(rhsmFacts, Optional.empty());
      satelliteFacts = Objects.requireNonNullElse(satelliteFacts, Optional.empty());
      qpcFacts = Objects.requireNonNullElse(qpcFacts, Optional.empty());
    }
  }
}
