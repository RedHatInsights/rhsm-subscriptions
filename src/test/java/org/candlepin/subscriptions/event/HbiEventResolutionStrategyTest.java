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
package org.candlepin.subscriptions.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import org.candlepin.subscriptions.db.EventRecordRepository;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class HbiEventResolutionStrategyTest {

  @Mock private EventRecordRepository repo;

  private HbiEventResolutionStrategy strategy;

  @BeforeEach
  void setUp() {
    strategy = new HbiEventResolutionStrategy(repo);
  }

  private Event hbiEvent() {
    Event event = new Event();
    event.setOrgId("org-1");
    event.setInstanceId("instance-1");
    event.setTimestamp(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
    event.setServiceType("HBI_HOST");
    return event;
  }

  @Test
  void testNewHbiEventDoesNotConflictAndEventRecordReturned() {
    Event event = hbiEvent();
    // No conflicts found
    when(repo.findConflictingEvents(any())).thenReturn(List.of());

    List<EventRecord> result = strategy.resolve(List.of(event));

    assertEquals(1, result.size());
    assertEquals(event.getOrgId(), result.getFirst().getOrgId());
    assertEquals(event.getInstanceId(), result.getFirst().getInstanceId());
  }

  @Test
  void testNonHbiEventIsFilteredAndNoEventRecordReturned() {
    Event event = hbiEvent();
    event.setServiceType("NON_HBI_HOST");

    lenient().when(repo.findConflictingEvents(any())).thenReturn(List.of(new EventRecord(event)));

    List<EventRecord> listOfRecords = strategy.resolve(List.of(event));
    // NON hbi event should NOT return an event records
    assertTrue(listOfRecords.isEmpty());
  }

  @Test
  void testExistingHbiEventIsNotResolved() {
    Event event = hbiEvent();
    when(repo.findConflictingEvents(any())).thenReturn(List.of(new EventRecord(event)));
    // Found a conflict
    List<EventRecord> listOfRecords = strategy.resolve(List.of(event));

    assertTrue(listOfRecords.isEmpty());
  }

  @Test
  void testSupportsHbiServiceType() {
    Event event = hbiEvent();

    assertTrue(strategy.supports(event));
  }

  @Test
  void testDoesNotSupportHbiServiceType() {
    Event event = hbiEvent();
    event.setServiceType("NON_HBI_HOST");

    assertFalse(strategy.supports(event));
  }
}
