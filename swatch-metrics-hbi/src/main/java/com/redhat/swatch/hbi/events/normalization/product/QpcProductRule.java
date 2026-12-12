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

import com.redhat.swatch.hbi.events.normalization.facts.QpcFacts;
import com.redhat.swatch.hbi.events.normalization.product.ProductRule.ProductRuleContext;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

@ApplicationScoped
public class QpcProductRule implements ProductRule {

  public static final String RHEL = "RHEL";
  public static final String RHEL_FOR_X86 = "RHEL for x86";
  public static final String RHEL_FOR_ARM = "RHEL for ARM";
  public static final String RHEL_FOR_IBM_POWER = "RHEL for IBM Power";

  @Override
  public boolean appliesTo(ProductRuleContext context) {
    return context.qpcFacts().map(QpcFacts::getProducts).orElse(Set.of()).contains(RHEL);
  }

  @Override
  public Set<String> getFilteredProductTags(ProductRuleContext context) {
    Set<String> products = new HashSet<>();
    Set<String> systemProfileProductIds =
        Optional.ofNullable(context.systemProfileFacts().getProductIds()).orElse(Set.of());
    String arch = context.systemProfileFacts().getArch();

    if (arch != null && systemProfileProductIds.isEmpty()) {
      String rhelVariant = mapArchitectureToRhelVariant(arch);
      if (rhelVariant != null) {
        products.add(rhelVariant);
      }
    }
    products.add(RHEL);
    return products;
  }

  private String mapArchitectureToRhelVariant(String arch) {
    return switch (arch) {
      case "x86_64", "i686", "i386" -> RHEL_FOR_X86;
      case "aarch64" -> RHEL_FOR_ARM;
      case "ppc64le" -> RHEL_FOR_IBM_POWER;
      default -> null;
    };
  }
}
