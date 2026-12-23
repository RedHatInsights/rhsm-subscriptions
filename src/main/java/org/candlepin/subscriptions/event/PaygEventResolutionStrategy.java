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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.candlepin.subscriptions.db.EventRecordRepository;
import org.candlepin.subscriptions.db.model.EventKey;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.Event.AmendmentType;
import org.candlepin.subscriptions.json.Measurement;
import org.springframework.stereotype.Component;

/**
 * Resolves conflicting {@link org.candlepin.subscriptions.db.model.EventRecord}s for PAYG (non-HBI)
 * incoming {@link org.candlepin.subscriptions.json.Event} messages. A conflict occurs when an
 * incoming event shares the same {@link org.candlepin.subscriptions.db.model.EventKey} as existing
 * event records in the DB. Since event records can share the same org_id, timestamp, and
 * instance_id, all existing matching records are included during resolution.
 *
 * <p>Conflict resolution is done per product tag since buckets are product_id (tag) based and
 * measurements apply to each bucket.
 *
 * <pre>
 * Example Conflict/Resolutions:
 *
 * No Conflicts
 *  - Incoming event is valid and no resolution required.
 * Conflicting event with equal measurements
 *  - Incoming Event is ignored.
 * Conflicting event with different measurements
 *  - EventRecord added with a negative accumulative measurement value
 *  - e.g. An incoming event has a measurement of 10 cores. An existing EventRecord matching
 *         the incoming event's Event Key has a measurement of 20 cores. An EventRecord would
 *         be created with a cores value of -10 and another EventRecord created to apply the
 *         new value of 20 cores.
 * Conflicting event with different product tags.
 *  - Amendments are created based on measurement coverage for each included tag.
 *  - e.g. An incoming event has a measurement of 6 cores for tags T1 and T2. An existing
 *         EventRecord, matching the incoming EventKey, has a measurement of 6 cores for
 *         tag T1. In this case, since the existing event already has a cores measurement
 *         for T1, a DEDUCTION event (cores: -6) will be created for T1's cores value, and
 *         the incoming Event will be persisted as is. This ensures that both T1 and T2's
 *         cores values will remain at 6.
 * </pre>
 */
@Component
@Slf4j
public class PaygEventResolutionStrategy implements EventResolutionStrategy {

  private final EventRecordRepository eventRecordRepository;
  private final ResolvedEventMapper resolvedEventMapper;
  private final EventNormalizer normalizer;

  public PaygEventResolutionStrategy(
      EventRecordRepository eventRecordRepository,
      ResolvedEventMapper resolvedEventMapper,
      EventNormalizer normalizer) {
    this.eventRecordRepository = eventRecordRepository;
    this.resolvedEventMapper = resolvedEventMapper;
    this.normalizer = normalizer;
  }

  @Override
  public boolean supports(Event event) {
    return !"HBI_HOST".equalsIgnoreCase(event.getServiceType());
  }

  @Override
  public List<EventRecord> resolve(List<Event> events) {
    log.info("Resolving existing events for incoming batch.");
    Map<EventKey, List<Event>> eventsToResolve =
        events.stream()
            .flatMap(event -> normalizer.flattenEventUsage(event).stream())
            .collect(
                Collectors.groupingBy(
                    EventKey::fromEvent, LinkedHashMap::new, Collectors.toList()));

    Map<EventKey, List<Event>> allConflicting = getConflictingEvents(eventsToResolve.keySet());

    // Resolve any conflicting events.
    List<EventRecord> resolvedEvents = new ArrayList<>();
    eventsToResolve.forEach((key, eventList) -> {
      UsageConflictTracker tracker =
          new UsageConflictTracker(allConflicting.getOrDefault(key, List.of()));
      eventList.forEach(event -> {
        // Each event should only have a single conflict key since events
        // were normalized by (tag,measurement).
        UsageConflictKey conflictKey = tracker.getConflictKeyForEvent(event);
        List<Event> newlyResolvedEvents = new ArrayList<>();
        if (tracker.contains(conflictKey)) {
          Event conflictingEvent = tracker.getLatest(conflictKey);
          Measurement conflictingMeasurement =
              findMeasurement(conflictingEvent, conflictKey.getMetricId());

          if (!amendmentRequired(event, conflictingEvent, conflictKey.getMetricId())) {
            log.debug(
                "The incoming event does not require amendments for {}: {}",
                conflictKey.getMetricId(),
                event);
            return;
          }

          Event deductionEvent = createRecordFrom(conflictingEvent);
          deductionEvent.setProductTag(Set.of(conflictKey.getProductTag()));
          deductionEvent.setAmendmentType(AmendmentType.DEDUCTION);
          Measurement measurement =
              new Measurement()
                  .withMetricId(conflictingMeasurement.getMetricId())
                  .withValue(conflictingMeasurement.getValue() * -1)
                  .withProductTag(conflictingMeasurement.getProductTag());
          deductionEvent.setMeasurements(List.of(measurement));
          newlyResolvedEvents.add(deductionEvent);
        }

        newlyResolvedEvents.add(event);
        allConflicting.putIfAbsent(key, new ArrayList<>());
        allConflicting.get(key).addAll(newlyResolvedEvents);
        resolvedEvents.addAll(newlyResolvedEvents.stream().map(EventRecord::new).toList());
        tracker.track(event);
      });
    });

    log.info(
        "Finishing resolving events for incoming batch. In={} Resolved={}",
        events.size(),
        resolvedEvents.size());
    return resolvedEvents;
  }

  private Map<EventKey, List<Event>> getConflictingEvents(Set<EventKey> eventKeys) {
    return eventRecordRepository.findConflictingEvents(eventKeys).stream()
        .map(EventRecord::getEvent)
        .flatMap(event -> normalizer.flattenEventUsage(event).stream())
        .collect(
            Collectors.groupingBy(EventKey::fromEvent, LinkedHashMap::new, Collectors.toList()));
  }

  private Event createRecordFrom(Event from) {
    Event target = new Event();
    resolvedEventMapper.update(target, from);
    return target;
  }

  private boolean amendmentRequired(Event incomingEvent, Event resolvedEvent, String metricId) {
    UsageDescriptor incomingEventDescriptor = new UsageDescriptor(incomingEvent);
    UsageDescriptor resolvedEventDescriptor = new UsageDescriptor(resolvedEvent);

    Measurement incomingMeasurement = findMeasurement(incomingEvent, metricId);
    Measurement conflictingMeasurement = findMeasurement(resolvedEvent, metricId);
    boolean measurementEqual =
        Objects.equals(incomingMeasurement.getValue(), conflictingMeasurement.getValue());

    return !measurementEqual || !incomingEventDescriptor.equals(resolvedEventDescriptor);
  }

  private Measurement findMeasurement(Event event, String metricId) {
    return Optional.ofNullable(event.getMeasurements()).orElse(List.of()).stream()
        .filter(m -> StringUtils.equals(m.getMetricId(), metricId))
        .findFirst()
        .orElseThrow(() ->
            new RuntimeException(
                String.format(
                    "Could not find measurement metricId=%s for eventId=%s; availableMeasurements=%s",
                    metricId, event.getEventId(), event.getMeasurements())));
  }
}
