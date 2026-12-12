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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.redhat.swatch.hbi.events.normalization.facts.QpcFacts;
import com.redhat.swatch.hbi.events.normalization.facts.RhsmFacts;
import com.redhat.swatch.hbi.events.normalization.facts.SatelliteFacts;
import com.redhat.swatch.hbi.events.normalization.facts.SystemProfileFacts;
import com.redhat.swatch.hbi.events.normalization.product.ProductRule.ProductRuleContext;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProductRuleTest {

  private static final Set<String> METRIC_IDS = Set.of("Cores", "Sockets");
  private static final String WORKSTATION_ROLE = "Red Hat Enterprise Linux Workstation";

  private final ProductRule systemProfileRule = new SystemProfileProductIdsProductRule();
  private final ProductRule satelliteRule = new SatelliteRoleProductRule();
  private final ProductRule rhsmRule = new RhsmProductsProductRule();
  private final ProductRule qpcRule = new QpcProductRule();

  @Test
  void noRulesApplyWhenFactReferencesAreNull() {
    var context = new ProductRuleContext(null, null, null, null, METRIC_IDS, false);

    assertFalse(systemProfileRule.appliesTo(context));
    assertFalse(satelliteRule.appliesTo(context));
    assertFalse(rhsmRule.appliesTo(context));
    assertFalse(qpcRule.appliesTo(context));
  }

  @Test
  void systemProfileRuleIgnoresNullProductIds() {
    var context =
        new ProductRuleContext(
            systemProfile("x86_64", null),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            METRIC_IDS,
            false);

    assertFalse(systemProfileRule.appliesTo(context));
  }

  @Test
  void systemProfileRuleResolvesProductIds() {
    var context =
        new ProductRuleContext(
            systemProfile("x86_64", Set.of("69", "408")),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            METRIC_IDS,
            false);

    assertTrue(systemProfileRule.appliesTo(context));
    assertEquals(Set.of("RHEL for x86"), systemProfileRule.getFilteredProductTags(context));
  }

  @Test
  void satelliteRuleRequiresNonemptyRole() {
    var context =
        new ProductRuleContext(
            null,
            Optional.empty(),
            Optional.of(new SatelliteFacts(null, null, "", null)),
            Optional.empty(),
            METRIC_IDS,
            false);

    assertFalse(satelliteRule.appliesTo(context));
  }

  @Test
  void satelliteRuleResolvesRoleWithoutSystemProfile() {
    var context =
        new ProductRuleContext(
            null,
            Optional.empty(),
            Optional.of(new SatelliteFacts(null, null, WORKSTATION_ROLE, null)),
            Optional.empty(),
            METRIC_IDS,
            false);

    assertTrue(satelliteRule.appliesTo(context));
    assertEquals(Set.of("RHEL Workstation"), satelliteRule.getFilteredProductTags(context));
  }

  @Test
  void rhsmRuleIgnoresMissingRoleAndProductIds() {
    var context = rhsmContext(null, null, false);

    assertFalse(rhsmRule.appliesTo(context));
  }

  @Test
  void rhsmRuleResolvesRoleWithNullProductIds() {
    var context = rhsmContext(WORKSTATION_ROLE, null, false);

    assertTrue(rhsmRule.appliesTo(context));
    assertEquals(Set.of("RHEL Workstation"), rhsmRule.getFilteredProductTags(context));
  }

  @Test
  void rhsmRuleResolvesProductIdsWithNullRole() {
    var context = rhsmContext(null, Set.of("69", "408"), false);

    assertTrue(rhsmRule.appliesTo(context));
    assertEquals(Set.of("RHEL for x86"), rhsmRule.getFilteredProductTags(context));
  }

  @Test
  void rhsmRuleSkipsFactsWhenRequested() {
    assertFalse(rhsmRule.appliesTo(rhsmContext(WORKSTATION_ROLE, Set.of("69", "408"), true)));
  }

  @Test
  void qpcRuleIgnoresNullProductSet() {
    assertFalse(qpcRule.appliesTo(qpcContext(null, null)));
  }

  @ParameterizedTest
  @CsvSource({
    "x86_64, RHEL for x86",
    "i686, RHEL for x86",
    "i386, RHEL for x86",
    "aarch64, RHEL for ARM",
    "ppc64le, RHEL for IBM Power"
  })
  void qpcRuleUsesArchitectureWhenSystemProfileProductIdsAreNull(String arch, String tag) {
    var context = qpcContext(systemProfile(arch, null), Set.of("RHEL"));

    assertTrue(qpcRule.appliesTo(context));
    assertEquals(Set.of("RHEL", tag), qpcRule.getFilteredProductTags(context));
  }

  @Test
  void qpcRuleReturnsGenericRhelWithoutSystemProfile() {
    var context = qpcContext(null, Set.of("RHEL"));

    assertTrue(qpcRule.appliesTo(context));
    assertEquals(Set.of("RHEL"), qpcRule.getFilteredProductTags(context));
  }

  @Test
  void qpcRuleReturnsGenericRhelWhenSystemProfileHasProductIds() {
    var context = qpcContext(systemProfile("x86_64", Set.of("69")), Set.of("RHEL"));

    assertTrue(qpcRule.appliesTo(context));
    assertEquals(Set.of("RHEL"), qpcRule.getFilteredProductTags(context));
  }

  private static ProductRuleContext rhsmContext(
      String role, Set<String> productIds, boolean skipRhsmFacts) {
    return new ProductRuleContext(
        null,
        Optional.of(new RhsmFacts(null, null, null, null, role, null, null, null, productIds)),
        Optional.empty(),
        Optional.empty(),
        METRIC_IDS,
        skipRhsmFacts);
  }

  private static ProductRuleContext qpcContext(SystemProfileFacts profile, Set<String> products) {
    return new ProductRuleContext(
        profile,
        Optional.empty(),
        Optional.empty(),
        Optional.of(new QpcFacts(products)),
        METRIC_IDS,
        false);
  }

  private static SystemProfileFacts systemProfile(String arch, Set<String> productIds) {
    return new SystemProfileFacts(
        null, null, null, null, null, null, null, null, arch, false, false, productIds);
  }
}
