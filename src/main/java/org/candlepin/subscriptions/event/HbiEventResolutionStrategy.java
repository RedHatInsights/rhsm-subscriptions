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

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.candlepin.subscriptions.db.EventRecordRepository;
import org.candlepin.subscriptions.db.model.EventKey;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.springframework.stereotype.Component;

/**
 * Resolves incoming HBI (Host-Based Inventory) {@link org.candlepin.subscriptions.json.Event}
 * messages by deduplicating against existing records in the DB. An HBI event is a duplicate if an
 * {@link org.candlepin.subscriptions.db.model.EventRecord} with the same {@link
 * org.candlepin.subscriptions.db.model.EventKey} (orgId, instanceId, timestamp) already exists;
 * duplicates are silently dropped. Non-duplicate events are saved as new records.
 */
@Component
@Slf4j
public class HbiEventResolutionStrategy implements EventResolutionStrategy {

  private final EventRecordRepository eventRecordRepository;

  public HbiEventResolutionStrategy(EventRecordRepository eventRecordRepository) {
    this.eventRecordRepository = eventRecordRepository;
  }

  @Override
  public boolean supports(Event event) {
    return "HBI_HOST".equalsIgnoreCase(event.getServiceType());
  }

  @Override
  public List<EventRecord> resolve(List<Event> events) {
    List<Event> hbiEvents =
        events.stream()
            .filter(e -> {
              if (!supports(e)) {
                log.warn(
                    "HbiEventResolutionStrategy received non-HBI event: serviceType={}, eventId={}",
                    e.getServiceType(),
                    e.getEventId());
                return false;
              }
              return true;
            })
            .toList();

    if (hbiEvents.isEmpty()) {
      return List.of();
    }

    Set<EventKey> incomingKeys =
        hbiEvents.stream().map(EventKey::fromEvent).collect(Collectors.toSet());

    Set<EventKey> existingKeys =
        eventRecordRepository.findConflictingEvents(incomingKeys).stream()
            .map(EventRecord::getEvent)
            .filter(e -> "HBI_HOST".equalsIgnoreCase(e.getServiceType()))
            .map(EventKey::fromEvent)
            .collect(Collectors.toSet());

    return hbiEvents.stream()
        .filter(event -> {
          if (existingKeys.contains(EventKey.fromEvent(event))) {
            log.debug("Skipping already-persisted HBI event: eventId={}", event.getEventId());
            return false;
          }
          return true;
        })
        .map(EventRecord::new)
        .toList();
  }
}
