package com.kilogram.backendcore.dto;

import com.kilogram.backendcore.dto.response.NotificationResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationResponseJsonTest {

    @Test
    void readFlagIsSerialisedUnderTheNameTheFrontendReads() throws Exception {
        String json = JsonMapper.builder().build()
                .writeValueAsString(NotificationResponse.builder().isRead(true).build());

        assertThat(json).contains("\"isRead\":true").doesNotContain("\"read\":");
    }
}
