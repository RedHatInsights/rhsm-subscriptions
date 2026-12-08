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
package com.redhat.swatch.hbi.events.normalization;

import com.redhat.swatch.configuration.registry.SubscriptionDefinition;
import com.redhat.swatch.configuration.util.MetricIdUtils;
import com.redhat.swatch.hbi.events.normalization.facts.QpcFacts;
import com.redhat.swatch.hbi.events.normalization.facts.RhsmFacts;
import com.redhat.swatch.hbi.events.normalization.facts.SatelliteFacts;
import com.redhat.swatch.hbi.events.normalization.facts.SystemProfileFacts;
import com.redhat.swatch.hbi.events.normalization.product.ProductRule;
import com.redhat.swatch.hbi.events.normalization.product.ProductRule.ProductRuleContext;
import com.redhat.swatch.hbi.events.normalization.product.QpcProductRule;
import com.redhat.swatch.hbi.events.normalization.product.RhsmProductsProductRule;
import com.redhat.swatch.hbi.events.normalization.product.SatelliteRoleProductRule;
import com.redhat.swatch.hbi.events.normalization.product.SystemProfileProductIdsProductRule;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@ApplicationScoped
public class ProductNormalizer {

  private static final Set<String> APPLICABLE_METRIC_IDS =
      Set.of(MetricIdUtils.getCores().toString(), MetricIdUtils.getSockets().toString());

  private final List<ProductRule> productRules;

  @Inject
  public ProductNormalizer(
      SystemProfileProductIdsProductRule systemProfileProductIdsProductRule,
      SatelliteRoleProductRule satelliteRoleProductRule,
      RhsmProductsProductRule rhsmProductsProductRule,
      QpcProductRule qpcProductRule) {
    this.productRules =
        List.of(
            systemProfileProductIdsProductRule,
            satelliteRoleProductRule,
            rhsmProductsProductRule,
            qpcProductRule);
  }

  public NormalizedProducts normalizeProducts(
      SystemProfileFacts systemProfileFacts,
      Optional<RhsmFacts> rhsmFacts,
      Optional<SatelliteFacts> satelliteFacts,
      Optional<QpcFacts> qpcFacts,
      boolean skipRhsmFacts) {
    ProductRuleContext context =
        createContext(
            APPLICABLE_METRIC_IDS,
            systemProfileFacts,
            rhsmFacts,
            satelliteFacts,
            qpcFacts,
            skipRhsmFacts);

    return new NormalizedProducts(collectProductTags(context), collectProductIds(context));
  }

  private Set<String> collectProductIds(ProductRuleContext context) {
    Set<String> productIds = new HashSet<>();

    if (context.systemProfileFacts().getProductIds() != null) {
      productIds.addAll(context.systemProfileFacts().getProductIds());
    }

    if (!context.skipRhsmFacts()) {
      context.rhsmFacts().map(RhsmFacts::getProductIds).ifPresent(productIds::addAll);
    }

    return productIds;
  }

  private Set<String> collectProductTags(ProductRuleContext context) {
    Set<String> productTags = new HashSet<>();

    for (ProductRule productRule : productRules) {
      if (productRule.appliesTo(context)) {
        productTags.addAll(productRule.getFilteredProductTags(context));
      }
    }

    normalizeRhelVariants(productTags);
    SubscriptionDefinition.pruneIncludedProducts(productTags);
    return productTags;
  }

  /**
   * Applies the source rules and included-product pruning for the requested metric. Uses the same
   * source rules as {@link #normalizeProducts(SystemProfileFacts, Optional, Optional, Optional,
   * boolean)}.
   */
  public Set<String> getProductTagsForMetric(
      String metricId,
      SystemProfileFacts systemProfileFacts,
      Optional<RhsmFacts> rhsmFacts,
      Optional<SatelliteFacts> satelliteFacts,
      Optional<QpcFacts> qpcFacts,
      boolean skipRhsmFacts) {
    ProductRuleContext context =
        createContext(
            Set.of(metricId),
            systemProfileFacts,
            rhsmFacts,
            satelliteFacts,
            qpcFacts,
            skipRhsmFacts);

    return collectProductTags(context).stream()
        .filter(tag -> SubscriptionDefinition.variantSupportsMetric(tag, metricId))
        .collect(Collectors.toSet());
  }

  private ProductRuleContext createContext(
      Set<String> metricIds,
      SystemProfileFacts systemProfileFacts,
      Optional<RhsmFacts> rhsmFacts,
      Optional<SatelliteFacts> satelliteFacts,
      Optional<QpcFacts> qpcFacts,
      boolean skipRhsmFacts) {
    return new ProductRuleContext(
        systemProfileFacts, rhsmFacts, satelliteFacts, qpcFacts, metricIds, skipRhsmFacts);
  }

  private void normalizeRhelVariants(Set<String> productTags) {
    long variantCount =
        productTags.stream()
            .filter(tag -> tag.startsWith("RHEL ") && !tag.startsWith("RHEL for "))
            .count();
    boolean hasRhel = productTags.contains("RHEL");

    if ((variantCount == 0 && hasRhel) || variantCount > 1) {
      log.debug(
          "RHEL with {} variants (expected 1): {}. Not adding 'RHEL Ungrouped' - not a supported product",
          variantCount,
          productTags);
    }
  }
}
