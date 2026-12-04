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

import com.redhat.swatch.hbi.events.configuration.ApplicationConfiguration;
import com.redhat.swatch.hbi.events.configuration.Channels;
import com.redhat.swatch.hbi.events.repository.HbiEventOutbox;
import com.redhat.swatch.hbi.events.repository.HbiEventOutboxRepository;
import com.redhat.swatch.kafka.EmitterService;
import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import lombok.AllArgsConstructor;
import lombok.Synchronized;
import lombok.extern.slf4j.Slf4j;
import org.candlepin.subscriptions.json.Event;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;

@Slf4j
@AllArgsConstructor
@ApplicationScoped
public class HbiEventOutboxService {

  @Inject ApplicationConfiguration config;
  @Inject HbiEventOutboxRepository repository;
  @Inject FeatureFlags featureFlags;

  private final EmitterService<Event> emitter;

  @Inject
  public HbiEventOutboxService(
      @Channel(Channels.SWATCH_EVENTS_OUT) Emitter<Event> swatchEventEmitter) {
    this.emitter = new EmitterService<>(swatchEventEmitter);
  }

  @Synchronized
  public long flushOutboxRecords(AtomicLong flushCount) {
    log.info("Flushing outbox records in batches of {}", config.getOutboxFlushBatchSize());
    int throttleCount = config.getEventThrottleCount();
    long runCount = 0L;

    // Process all existing outbox records in batches.
    while (true) {
      log.debug("Flushing next batch of {} records", config.getOutboxFlushBatchSize());

      // Use batch-local counter to preserve progress only on successful batch commit
      AtomicLong batchCounter = new AtomicLong(flushCount.get());
      long batchSize = flushNextBatch(batchCounter, throttleCount);

      // No more records to flush, so we are done.
      if (batchSize == 0) {
        break;
      }

      // Update shared counter only after successful batch processing
      flushCount.set(batchCounter.get());
      runCount += batchSize;
    }
    log.info("Flushed {} outbox record(s)", runCount);
    return runCount;
  }

  @Transactional
  long flushNextBatch(AtomicLong flushCount, int throttleCount) {
    List<HbiEventOutbox> batch = repository.findAllWithLock(config.getOutboxFlushBatchSize());

    for (HbiEventOutbox entity : batch) {
      if (featureFlags.emitEvents()
          && (!featureFlags.enableEventThrottling()
              // we have reached the throttle count
              || flushCount.intValue() % throttleCount == 0
              // this is the first event
              || flushCount.intValue() == 0L)) {
        log.debug("Sending swatch event: {}", entity.getSwatchEventJson());
        if (flushCount.intValue() % throttleCount == 0) {
          // reset the counter, this will not cause the next event to be sent
          // as the count will be incremented at the end of the loop
          flushCount.set(0L);
        }
        sendSwatchEvent(entity.getSwatchEventJson());
      } else {
        log.debug(
            "Swatch event sending {}. Would have sent: {}",
            featureFlags.emitEvents() ? "throttled" : "disabled",
            entity.getSwatchEventJson());
      }
      repository.delete(entity);
      flushCount.incrementAndGet();
    }
    return batch.size();
  }

  private void sendSwatchEvent(Event eventToSend) {
    emitter.send(
        Message.of(eventToSend)
            .addMetadata(
                OutgoingKafkaRecordMetadata.builder().withKey(eventToSend.getOrgId()).build()));
  }
}
