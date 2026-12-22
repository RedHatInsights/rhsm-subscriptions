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

import static com.redhat.swatch.hbi.events.configuration.Channels.HBI_HOST_EVENTS_IN;
import static com.redhat.swatch.hbi.events.configuration.Channels.HBI_HOST_EVENTS_ORG_ID_OUT;

import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Outgoing;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rekeys incoming HBI host events (keyed by host id) by org_id and forwards them to the
 * org_id-keyed topic so that all events for a given org land on the same partition.
 *
 * <p>The message payload is forwarded as the original raw bytes; only the record key changes.
 * Messages without a resolvable org_id are forwarded unkeyed so that no events are dropped.
 */
@Slf4j
@ApplicationScoped
public class HbiEventRekeyer {

  private final JsonMapper objectMapper;

  public HbiEventRekeyer(JsonMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  @Incoming(HBI_HOST_EVENTS_IN)
  @Outgoing(HBI_HOST_EVENTS_ORG_ID_OUT)
  public Message<byte[]> rekey(Message<byte[]> message) {
    String orgId = extractOrgId(message.getPayload());
    if (orgId == null) {
      log.warn("Unable to determine org_id for incoming HBI event; forwarding without a key.");
      return message;
    }
    return message.addMetadata(OutgoingKafkaRecordMetadata.builder().withKey(orgId).build());
  }

  private String extractOrgId(byte[] payload) {
    try {
      JsonNode root = objectMapper.readValue(payload, JsonNode.class);
      // created/updated events carry org_id on the host; delete events carry it at the root.
      JsonNode orgId = root.path("host").path("org_id");
      if (orgId.isMissingNode() || orgId.isNull()) {
        orgId = root.path("org_id");
      }
      if (!orgId.isMissingNode() && !orgId.isNull()) {
        return orgId.asString();
      }
    } catch (JacksonException | IllegalArgumentException e) {
      log.warn("Failed to parse incoming HBI event while extracting org_id.", e);
    }
    return null;
  }
}
