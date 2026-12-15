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
package com.redhat.swatch.contract.product.umb;

import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.dataformat.xml.annotation.JacksonXmlText;

@Data
@NoArgsConstructor
@JsonNaming(PropertyNamingStrategies.KebabCaseStrategy.class)
public class Reference {
  private String system;
  private String entityName;
  private String qualifier;
  @JacksonXmlText private String value;

  @Builder
  Reference(String system, String entityName, String qualifier, String value) {
    this.system = system;
    this.entityName = entityName;
    this.qualifier = qualifier;
    this.value = value;
  }

  public String getSystem() {
    if (system == null) {
      return null;
    }
    return system.strip();
  }

  public String getEntityName() {
    if (entityName == null) {
      return null;
    }
    return entityName.strip();
  }

  public String getQualifier() {
    if (qualifier == null) {
      return null;
    }
    return qualifier.strip();
  }
}
