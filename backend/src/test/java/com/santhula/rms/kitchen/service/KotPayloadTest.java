package com.santhula.rms.kitchen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.santhula.rms.kitchen.domain.Kot;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The KOT event payload (components/events.yaml KotEventPayload) carries the takeaway token (CR-1, P1-KOT-02). */
class KotPayloadTest {

    @Test
    void P1_KOT_02_CR1_tokenIsInThePayloadOfATakeawayTicket_andLeftOutOtherwise() {
        Kot kot = new Kot(UUID.randomUUID(), UUID.randomUUID(), 7, UUID.randomUUID(), UUID.randomUUID(), Instant.now(), false);
        Map<String, Object> takeaway = KotService.payload(kot, 12, "5");
        assertThat(takeaway).containsEntry("tokenNo", "5").containsEntry("kotNo", 7).containsEntry("orderNo", 12)
                .containsEntry("status", "NEW").containsEntry("resent", false);
        assertThat(KotService.payload(kot, 12, null)).doesNotContainKey("tokenNo");
    }
}
