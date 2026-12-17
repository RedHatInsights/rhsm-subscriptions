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
