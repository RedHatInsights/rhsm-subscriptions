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
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.candlepin.subscriptions.db.model.EventRecord;
import org.candlepin.subscriptions.json.Event;
import org.candlepin.subscriptions.json.TargetHost;
import org.candlepin.subscriptions.json.UsageEvent;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class EventToUsageEventMapper {

  public Optional<UsageEvent> mapToUsageEvent(EventRecord eventRecord) {
    log.debug("Mapping EventRecord to UsageEvent. eventId={}", eventRecord.getEventId());

    Event event = eventRecord.getEvent();

    if (event.getMeasurements() == null || event.getMeasurements().isEmpty()) {
      log.warn(
          "Event not mapped to UsageEvent! The Event has empty measurements. eventId={}",
          event.getEventId());
      return Optional.empty();
    }

    boolean measurementsHaveProductTags =
        event.getMeasurements().stream()
            .anyMatch(m -> m.getProductTag() != null && !m.getProductTag().isBlank());

    boolean hasTopLevelProductTag =
        event.getProductTag() != null && !event.getProductTag().isEmpty();

    if (!measurementsHaveProductTags && !hasTopLevelProductTag) {
      log.warn(
          "Event not mapped to UsageEvent! No product_tag found (neither in measurements nor at top level). eventId={}",
          event.getEventId());
      return Optional.empty();
    }

    UsageEvent usageEvent = new UsageEvent();
    usageEvent.setOrgId(event.getOrgId());
    usageEvent.setServiceType(event.getServiceType());
    usageEvent.setTimestamp(event.getTimestamp());

    usageEvent.setEventRecordId(resolveEventRecordId(eventRecord, event));

    usageEvent.setTargetHost(buildTargetHost(event));

    List<org.candlepin.subscriptions.json.Measurement> mappedMeasurements = new ArrayList<>();

    if (measurementsHaveProductTags) {
      for (org.candlepin.subscriptions.json.Measurement measurement : event.getMeasurements()) {
        if (measurement.getProductTag() != null && !measurement.getProductTag().isBlank()) {
          if (measurement.getValue() == null) {
            log.warn(
                "Skipping measurement with null value for event eventId={}, metricId={}, productTag={}",
                event.getEventId(),
                measurement.getMetricId(),
                measurement.getProductTag());
            continue;
          }
          org.candlepin.subscriptions.json.Measurement mappedMeasurement =
              new org.candlepin.subscriptions.json.Measurement();
          mappedMeasurement.setProductTag(measurement.getProductTag());
          mappedMeasurement.setMetricId(measurement.getMetricId());
          mappedMeasurement.setValue(measurement.getValue());
          mappedMeasurements.add(mappedMeasurement);
        } else {
          log.warn("Could not find product tag for the event with an id of {}", event.getEventId());
        }
      }
    } else {
      for (String productTag : event.getProductTag()) {
        for (org.candlepin.subscriptions.json.Measurement measurement : event.getMeasurements()) {
          if (measurement.getValue() == null) {
            log.warn(
                "Skipping measurement with null value for event eventId={}, metricId={}, productTag={}",
                event.getEventId(),
                measurement.getMetricId(),
                productTag);
            continue;
          }
          org.candlepin.subscriptions.json.Measurement mappedMeasurement =
              new org.candlepin.subscriptions.json.Measurement();
          mappedMeasurement.setProductTag(productTag);
          mappedMeasurement.setMetricId(measurement.getMetricId());
          mappedMeasurement.setValue(measurement.getValue());
          mappedMeasurements.add(mappedMeasurement);
        }
      }
    }

    usageEvent.setMeasurements(mappedMeasurements);

    log.debug(
        "Successfully mapped Event to UsageEvent. eventId={}, measurements={}",
        event.getEventId(),
        mappedMeasurements.size());
    return Optional.of(usageEvent);
  }

  private String resolveEventRecordId(EventRecord eventRecord, Event event) {
    String eventRecordId = null;
    if (eventRecord.getEventId() != null) {
      eventRecordId = eventRecord.getEventId().toString();
    } else if (event.getEventId() != null) {
      eventRecordId = event.getEventId().toString();
    }

    if (eventRecordId == null) {
      log.warn(
          "UsageEvent will have null eventRecordId! Both EventRecord.eventId and Event.eventId are null. "
              + "This may cause downstream lookup failures. event={}",
          event);
    }

    return eventRecordId;
  }

  private TargetHost buildTargetHost(Event event) {
    TargetHost targetHost = new TargetHost();
    targetHost.setInstanceId(event.getInstanceId());
    targetHost.setDisplayName(
        Optional.ofNullable(event.getDisplayName()).flatMap(opt -> opt).orElse(null));

    return targetHost;
  }
}
