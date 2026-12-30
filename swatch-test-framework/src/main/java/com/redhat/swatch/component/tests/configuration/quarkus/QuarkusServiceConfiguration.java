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
package com.redhat.swatch.component.tests.configuration.quarkus;

public final class QuarkusServiceConfiguration {
  private String expectedLog = "Installed features";
  private String target = "managed";
  private String baseUrl;
  private String managementUrl;
  private String healthPath = "/health";
  private String openApiPath = "/q/openapi";
  private String expectedOpenApiTitle;

  public String getExpectedLog() {
    return expectedLog;
  }

  public void setExpectedLog(String expectedLog) {
    this.expectedLog = expectedLog;
  }

  public String getTarget() {
    return target;
  }

  public void setTarget(String target) {
    this.target = target;
  }

  public String getBaseUrl() {
    return baseUrl;
  }

  public void setBaseUrl(String baseUrl) {
    this.baseUrl = baseUrl;
  }

  public String getManagementUrl() {
    return managementUrl;
  }

  public void setManagementUrl(String managementUrl) {
    this.managementUrl = managementUrl;
  }

  public String getHealthPath() {
    return healthPath;
  }

  public void setHealthPath(String healthPath) {
    this.healthPath = healthPath;
  }

  public String getOpenApiPath() {
    return openApiPath;
  }

  public void setOpenApiPath(String openApiPath) {
    this.openApiPath = openApiPath;
  }

  public String getExpectedOpenApiTitle() {
    return expectedOpenApiTitle;
  }

  public void setExpectedOpenApiTitle(String expectedOpenApiTitle) {
    this.expectedOpenApiTitle = expectedOpenApiTitle;
  }
}
