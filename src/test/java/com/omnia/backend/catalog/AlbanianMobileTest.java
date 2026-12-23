package com.omnia.backend.catalog;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AlbanianMobileTest {

    @ParameterizedTest
    @ValueSource(strings = {"0691234567", "069 123 4567", "+355 69 123 4567", "00355691234567", "355691234567",
            "+355 069 123 4567", "69-123-4567", "(069) 123.4567"})
    void theWaysPeopleWriteOneNumber(String phone) {
        assertEquals("+355691234567", AlbanianMobile.normalize(phone));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"042345678", "0651234567", "069123456", "06912345678", "+393331234567", "+38344123456",
            "0690000000", "0681111111", "abc", "069 123 456a"})
    void notAnAlbanianMobile(String phone) {
        assertNull(AlbanianMobile.normalize(phone));
    }
}
