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
package com.redhat.swatch.component.tests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SwatchServiceTest {

  private static final String METRIC_PREFIX = "swatch_utilization_over_usage";
  private static final String METRIC_NAME = METRIC_PREFIX + "_total";
  private static final String TAG = "metric_id=\"Cores\"";
  private static final String EXEMPLAR = " # {trace_id=\"abc\"} 2.5\n";

  private static double metricValue(String metrics) {
    return SwatchService.getMetricValue(metrics, METRIC_NAME, TAG);
  }

  @Test
  void shouldReadPrometheusSampleWithoutExemplar() {
    String metrics = METRIC_NAME + "{" + TAG + "} 1.0\n";

    assertEquals(1.0, metricValue(metrics), 0.0);
  }

  @Test
  void shouldReadPrometheusSampleWithExemplar() {
    String metrics = METRIC_NAME + "{" + TAG + "} 2.5" + EXEMPLAR;

    assertEquals(2.5, metricValue(metrics), 0.0);
  }
}
