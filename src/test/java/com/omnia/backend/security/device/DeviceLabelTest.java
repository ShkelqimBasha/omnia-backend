package com.omnia.backend.security.device;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class DeviceLabelTest {

    private static final String CHROME_WIN =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    @Test
    void aBrowserUpdateIsNotANewDevice() {
        String older = CHROME_WIN.replace("131.0.0.0", "130.0.6723.117");
        assertEquals(DeviceLabel.key(null, CHROME_WIN), DeviceLabel.key(null, older));
        assertNotEquals(DeviceLabel.key(null, CHROME_WIN), DeviceLabel.key(null, CHROME_WIN.replace("Windows NT", "Macintosh")));
    }

    @Test
    void theBrowserIdWinsOverTheUserAgent() {
        String id = "3f2c9d5e7a1b4c6d8e9f0a1b2c3d4e5f";
        assertEquals(DeviceLabel.key(id, CHROME_WIN), DeviceLabel.key(id, "anything else"));
        assertNotEquals(DeviceLabel.key(id, CHROME_WIN), DeviceLabel.key("another-browser-id-0001", CHROME_WIN));
        // Too short to be an id: ignored.
        assertEquals(DeviceLabel.key(null, CHROME_WIN), DeviceLabel.key("short", CHROME_WIN));
    }

    @Test
    void theSameDeviceOfAnotherUserHashesDifferently() {
        String key = DeviceLabel.key(null, CHROME_WIN);
        assertNotEquals(DeviceLabel.hash(1, key), DeviceLabel.hash(2, key));
        assertEquals(64, DeviceLabel.hash(1, key).length());
    }

    @Test
    void namesPeopleCanRead() {
        assertEquals("Chrome në Windows", DeviceLabel.name(CHROME_WIN));
        assertEquals("Aplikacioni Omnia në Android", DeviceLabel.name("Dalvik/2.1.0 (Linux; U; Android 14; SM-S908N Build/UP1A)"));
        assertEquals("Safari në iPhone/iPad",
                DeviceLabel.name("Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"));
        assertEquals("Pajisje e panjohur", DeviceLabel.name(null));
    }
}
