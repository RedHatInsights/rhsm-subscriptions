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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.redhat.swatch.aws.exception.AwsMissingCredentialsException;
import com.redhat.swatch.aws.test.resources.InMemoryMessageBrokerKafkaResource;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.profiles.Profile;
import software.amazon.awssdk.profiles.ProfileFile;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.marketplacemetering.MarketplaceMeteringClient;
import software.amazon.awssdk.utils.SdkAutoCloseable;

@QuarkusTest
@QuarkusTestResource(
    value = InMemoryMessageBrokerKafkaResource.class,
    restrictToAnnotatedClass = true)
class AwsCredentialsLookupTest {
  private static final String PROVIDER_TEST_SELLER_ACCOUNT = "provider-test-seller";
  private static final String CACHE_TEST_SELLER_ACCOUNT = "cache-test-seller";
  private static final String MISSING_AWS_SELLER_ACCOUNT = "missing";

  @InjectMock ProfileFile mockProfileFile;
  @Inject AwsCredentialsLookup lookup;

  @Test
  void testGetCredentialsProviderShouldThrowAwsMissingCredentialsException() {
    when(mockProfileFile.profile(MISSING_AWS_SELLER_ACCOUNT)).thenReturn(Optional.empty());
    assertThrows(
        AwsMissingCredentialsException.class,
        () -> lookup.getCredentialsProvider(MISSING_AWS_SELLER_ACCOUNT));
  }

  @Test
  void testGetCredentialsProviderShouldReturnNonCloseableAdapter() {
    givenKnownAwsSellerAccount(PROVIDER_TEST_SELLER_ACCOUNT);
    AwsCredentialsProvider provider = whenGetCredentialsProvider(PROVIDER_TEST_SELLER_ACCOUNT);
    assertFalse(provider instanceof SdkAutoCloseable);
  }

  @Test
  void testCachedProviderIsNotClosedWithMarketplaceClient() {
    givenKnownAwsSellerAccount(CACHE_TEST_SELLER_ACCOUNT);
    AwsCredentialsProvider provider = whenGetCredentialsProvider(CACHE_TEST_SELLER_ACCOUNT);

    whenCloseOneClientUsing(provider);

    lookup.getCredentialsProvider(CACHE_TEST_SELLER_ACCOUNT);
    verify(mockProfileFile).profile(CACHE_TEST_SELLER_ACCOUNT);
  }

  private void givenKnownAwsSellerAccount(String sellerAccount) {
    when(mockProfileFile.profile(sellerAccount))
        .thenReturn(Optional.of(Profile.builder().name("any").properties(Map.of()).build()));
  }

  private AwsCredentialsProvider whenGetCredentialsProvider(String sellerAccount) {
    return lookup.getCredentialsProvider(sellerAccount);
  }

  @SuppressWarnings("EmptyTryBlock")
  private static void whenCloseOneClientUsing(AwsCredentialsProvider provider) {
    try (var client =
        MarketplaceMeteringClient.builder()
            .region(Region.of("us-east-1"))
            .credentialsProvider(provider)
            .build()) {}
  }
}
