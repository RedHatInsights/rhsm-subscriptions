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
package com.redhat.swatch.hbi.events.services;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.redhat.swatch.hbi.events.dtos.hbi.HbiHostCreateUpdateEvent;
import com.redhat.swatch.hbi.events.repository.HbiEventOutbox;
import com.redhat.swatch.hbi.events.repository.HbiEventOutboxRepository;
import com.redhat.swatch.hbi.events.repository.HbiHostRelationship;
import com.redhat.swatch.hbi.events.repository.HbiHostRelationshipRepository;
import com.redhat.swatch.hbi.events.test.helpers.HbiEventTestData;
import com.redhat.swatch.hbi.events.test.helpers.HbiEventTestHelper;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;
import jakarta.persistence.PersistenceException;
import jakarta.transaction.RollbackException;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.Transactional;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class HbiEventConsumerTransactionBoundaryTest {
  @InjectSpy HbiHostRelationshipRepository repo;
  @InjectSpy HbiEventOutboxRepository outboxRepository;
  @Inject HbiEventTestHelper hbiEventTestHelper;
  @Inject TransactionSynchronizationRegistry tsr;
  @Inject HbiEventConsumer consumer;

  private HbiHostCreateUpdateEvent hbiEvent;
  private HbiHostRelationship expectedRelationship;

  @Transactional
  @BeforeEach
  void setup() {
    repo.deleteAll();
    outboxRepository.deleteAll();

    hbiEvent =
        hbiEventTestHelper.getCreateUpdateEvent(HbiEventTestData.getPhysicalRhelHostCreatedEvent());
    expectedRelationship = hbiEventTestHelper.relationshipFromHbiEvent(hbiEvent);
  }

  @Test
  void testHbiHostRelationshipNotPersistedIfOutboxRecordFailsToPersist() {
    var failure =
        new PersistenceException(
            "FORCED: Ensure that the database transaction is rolled back on failure.");
    doThrow(failure).when(outboxRepository).persist(any(HbiEventOutbox.class));

    assertSame(failure, assertThrows(PersistenceException.class, () -> consumer.consume(hbiEvent)));
    verify(repo, times(2)).persist(any(HbiHostRelationship.class));
    verify(outboxRepository, times(2)).persist(any(HbiEventOutbox.class));

    // If the outbox record could not be persisted, the relationship change should have
    // been rolled back.
    assertTrue(
        repo.findByOrgIdAndInventoryId(
                expectedRelationship.getOrgId(), expectedRelationship.getInventoryId())
            .isEmpty());
    assertTrue(outboxRepository.findByOrgId(expectedRelationship.getOrgId()).isEmpty());
  }

  @Test
  void testNothingPersistedIfDatabaseTransactionFails() {
    // After the real persist, schedule the transaction to roll back at commit time.
    doAnswer(
            inv -> {
              inv.callRealMethod();
              tsr.registerInterposedSynchronization(
                  new Synchronization() {
                    @Override
                    public void beforeCompletion() {
                      // Force the enclosing @Transactional method's commit to roll back
                      tsr.setRollbackOnly();
                    }

                    @Override
                    public void afterCompletion(int status) {}
                  });
              return null;
            })
        .when(outboxRepository)
        .persist(any(HbiEventOutbox.class));

    // Invoke the CDI bean synchronously so the retry finishes before the test ends.
    var failure = assertThrows(Exception.class, () -> consumer.consume(hbiEvent));
    assertTrue(
        ExceptionUtils.indexOfType(failure, RollbackException.class) >= 0,
        () -> "Expected a RollbackException in the cause chain: " + failure);
    verify(repo, times(2)).persist(any(HbiHostRelationship.class));
    verify(outboxRepository, times(2)).persist(any(HbiEventOutbox.class));

    // Make sure that the relationship is not found (transaction rolled back on commit)
    assertTrue(
        repo.findByOrgIdAndInventoryId(
                expectedRelationship.getOrgId(), expectedRelationship.getInventoryId())
            .isEmpty());
    assertTrue(outboxRepository.findByOrgId(expectedRelationship.getOrgId()).isEmpty());
  }
}
