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

import com.redhat.swatch.component.tests.utils.PooledRestAssured;
import java.util.Map;

public class WiremockService extends RestService {

  private static final String METADATA_TAG = "component-test-generated";

  @Override
  public void onTestStarted() {
    super.onTestStarted();

    deleteAllMappings();
    clearAllRequests();
  }

  public void deleteAllMappings() {
    given()
        .contentType("application/json")
        .header(PooledRestAssured.RETRYABLE_REQUEST_HEADER, "true")
        .body(Map.of("contains", METADATA_TAG))
        .when()
        .post("/__admin/mappings/remove-by-metadata")
        .then()
        .statusCode(200);
  }

  public void clearAllRequests() {
    given().when().delete("/__admin/requests").then().statusCode(200);
  }

  public int countRequests(String urlPattern) {
    var response =
        given().when().get("/__admin/requests").then().statusCode(200).extract().asString();
    return (int)
        response
            .lines()
            .filter(line -> line.contains("\"url\"") && line.contains(urlPattern))
            .count();
  }

  /**
   * Get the metadata tag used for WireMock stub identification.
   *
   * @return the metadata tag
   */
  public Map<String, String> getMetadataTags() {
    return Map.of(METADATA_TAG, "true");
  }

  public RbacAccessControlStubs forRbacAccessControl() {
    return new RbacAccessControlStubs(this);
  }

  public KesselAccessControlStubs forKesselAccessControl() {
    return new KesselAccessControlStubs(this);
  }
}
