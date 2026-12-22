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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.redhat.swatch.hbi.events.test.helpers.HbiEventTestData;
import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import java.nio.charset.StandardCharsets;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class HbiEventRekeyerTest {

  private static final String ORG_ID = "12345678";

  private final HbiEventRekeyer rekeyer = new HbiEventRekeyer(JsonMapper.builder().build());

  @Test
  void testRekeysCreatedEventByHostOrgId() {
    var result = rekeyer.rekey(message(HbiEventTestData.getPhysicalRhelHostCreatedEvent()));
    assertKey(result, ORG_ID);
    // Payload must be forwarded unmodified.
    assertEquals(
        HbiEventTestData.getPhysicalRhelHostCreatedEvent(),
        new String(result.getPayload(), StandardCharsets.UTF_8));
  }

  @Test
  void testRekeysDeletedEventByRootOrgId() {
    var result = rekeyer.rekey(message(HbiEventTestData.getHostDeletedEvent()));
    assertKey(result, ORG_ID);
  }

  @Test
  void testForwardsMessageWithoutOrgIdUnkeyed() {
    var result = rekeyer.rekey(message("{\"type\": \"unknown\"}"));
    assertFalse(result.getMetadata(OutgoingKafkaRecordMetadata.class).isPresent());
  }

  @Test
  void testForwardsUnparseableMessageUnkeyed() {
    var result = rekeyer.rekey(message("not json"));
    assertFalse(result.getMetadata(OutgoingKafkaRecordMetadata.class).isPresent());
    assertEquals("not json", new String(result.getPayload(), StandardCharsets.UTF_8));
  }

  private static Message<byte[]> message(String payload) {
    return Message.of(payload.getBytes(StandardCharsets.UTF_8));
  }

  private static void assertKey(Message<byte[]> message, String expectedOrgId) {
    var metadata = message.getMetadata(OutgoingKafkaRecordMetadata.class).orElseThrow();
    assertEquals(expectedOrgId, metadata.getKey());
  }
}
