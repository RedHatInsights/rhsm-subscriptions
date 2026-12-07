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
package com.redhat.swatch.aws.file;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.redhat.swatch.aws.exception.AwsMissingCredentialsException;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.profiles.ProfileFile;

/**
 * Loads AWS credentials by looking them up in AWS config by profile name.
 *
 * <p>Seller-account providers are reused from a bounded cache.
 */
@ApplicationScoped
public class AwsCredentialsLookup {

  private final Cache<String, ProfileCredentialsProvider> cache =
      Caffeine.newBuilder()
          .maximumSize(100)
          .expireAfterAccess(Duration.ofHours(1))
          .removalListener(AwsCredentialsLookup::onRemoval)
          .build();

  @Inject ProfileFile profileFile;

  public AwsCredentialsProvider getCredentialsProvider(String awsSellerAccount) {
    ProfileCredentialsProvider cached =
        cache.get(awsSellerAccount, this::createCredentialsFromProfile);
    // return a new instance of the provider, so the original cache provider is not closed
    // when closing the client.
    return new NonCloseableCredentialsProvider(cached);
  }

  private ProfileCredentialsProvider createCredentialsFromProfile(String awsSellerAccount) {
    if (profileFile.profile(awsSellerAccount).isEmpty()) {
      throw new AwsMissingCredentialsException(awsSellerAccount);
    }
    return ProfileCredentialsProvider.builder()
        .profileFile(profileFile)
        .profileName(awsSellerAccount)
        .build();
  }

  @PreDestroy
  void closeAll() {
    cache.invalidateAll();
    cache.cleanUp();
  }

  private static void onRemoval(
      String key, ProfileCredentialsProvider provider, RemovalCause cause) {
    provider.close();
  }

  private record NonCloseableCredentialsProvider(AwsCredentialsProvider delegate)
      implements AwsCredentialsProvider {
    @Override
    public AwsCredentials resolveCredentials() {
      return delegate.resolveCredentials();
    }
  }
}
