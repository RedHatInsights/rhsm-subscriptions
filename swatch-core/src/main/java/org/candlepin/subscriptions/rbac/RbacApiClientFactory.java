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
package org.candlepin.subscriptions.rbac;

import com.redhat.swatch.clients.TokenProvider;
import com.redhat.swatch.clients.rbac.RbacClientConfig;
import com.redhat.swatch.clients.rbac.SwatchRbacApi;
import java.util.Objects;
import org.springframework.beans.factory.FactoryBean;

/** FactoryBean that exposes the configured RBAC client. */
public class RbacApiClientFactory implements FactoryBean<SwatchRbacApi> {

  private final RbacClientConfig config;
  private final TokenProvider tokenProvider;

  public RbacApiClientFactory(RbacClientConfig config, TokenProvider tokenProvider) {
    this.config = Objects.requireNonNull(config, "config");
    this.tokenProvider = tokenProvider;
  }

  @Override
  public SwatchRbacApi getObject() {
    return new SwatchRbacApi(config, tokenProvider);
  }

  @Override
  public Class<?> getObjectType() {
    return SwatchRbacApi.class;
  }
}
