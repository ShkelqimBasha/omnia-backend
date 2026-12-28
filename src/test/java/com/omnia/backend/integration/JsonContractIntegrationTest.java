package com.omnia.backend.integration;

import com.omnia.backend.dto.request.CompanyEditorRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The JSON the web and Android clients rely on, checked on the application's own mapper. */
class JsonContractIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private JsonMapper json;

    record Sample(String zeta, String alpha, LocalDateTime at, boolean flag) {
    }

    @Test
    void keepsFieldOrderAndIsoDates() {
        assertEquals("{\"zeta\":\"z\",\"alpha\":\"a\",\"at\":\"2026-01-02T03:04:05\",\"flag\":true}",
                json.writeValueAsString(new Sample("z", "a", LocalDateTime.of(2026, 1, 2, 3, 4, 5), true)));
    }

    @Test
    void toleratesUnknownFieldsAndMissingPrimitives() {
        assertFalse(json.readValue("{\"extra\":1}", Sample.class).flag());
        assertFalse(json.readValue("{}", CompanyEditorRequest.class).isLatitudeProvided());
    }
}
