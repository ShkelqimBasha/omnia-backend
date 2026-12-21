package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.PageViewRequest;
import com.omnia.backend.security.throttle.RateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VisitServiceTest {
    private static final String VISITOR = "0123456789abcdef0123456789abcdef";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final VisitService visits =
            new VisitService(db, new RateLimiter(), Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC));

    @Test void onlyPublicPagesAreCounted() {
        assertEquals("/produkt/85", VisitService.cleanPath("/produkt/85?utm_source=tiktok#foto"));
        assertEquals("/", VisitService.cleanPath("/"));
        assertEquals("/kategori/11", VisitService.cleanPath("/kategori/11/"));
        assertNull(VisitService.cleanPath("/paneli"));
        assertNull(VisitService.cleanPath("/paneli/admin"));
        assertNull(VisitService.cleanPath("/api/health"));
        assertNull(VisitService.cleanPath("/porosite/OM-123"));
        assertNull(VisitService.cleanPath("/llogaria"));
        assertNull(VisitService.cleanPath("/fjalekalimi/rivendos"));
        assertEquals("/hyr", VisitService.cleanPath("/hyr"));
        assertNull(VisitService.cleanPath("produkt/85"));
        assertNull(VisitService.cleanPath("/a b<script>"));
        assertNull(VisitService.cleanPath("/" + "a".repeat(VisitService.MAX_PATH)));
        assertNull(VisitService.cleanPath(null));
    }

    @Test void productPagesCarryTheirProduct() {
        assertEquals(85L, VisitService.productIdOf("/produkt/85"));
        assertNull(VisitService.productIdOf("/produkte"));
        assertNull(VisitService.productIdOf("/produkt/85/foto"));
    }

    @Test void aVisitIsStoredWithADailyHashAndNeverTheKeyItself() {
        when(db.queryForObject(startsWith("SELECT salt"), eq(String.class), any())).thenReturn("s".repeat(64));

        assertTrue(visits.record(new PageViewRequest("/produkt/85?x=1", "tiktok", VISITOR)));

        String expected = VisitService.sha256("s".repeat(64) + VISITOR);
        verify(db).update(startsWith("INSERT INTO page_views"),
                eq(java.sql.Date.valueOf("2026-12-21")), any(), eq(expected), eq("/produkt/85"), eq(85L), eq("TIKTOK"));
        assertNotEquals(VISITOR, expected);
    }

    @Test void whatCannotBeCountedIsDroppedWithoutAnError() {
        assertFalse(visits.record(null));
        assertFalse(visits.record(new PageViewRequest("/paneli/admin", "DIRECT", VISITOR)));
        assertFalse(visits.record(new PageViewRequest("/", "MYSPACE", VISITOR)));
        assertFalse(visits.record(new PageViewRequest("/", "DIRECT", "203.0.113.7")));
        verifyNoInteractions(db);

        when(db.queryForObject(anyString(), eq(String.class), any())).thenThrow(new IllegalStateException("db down"));
        assertFalse(visits.record(new PageViewRequest("/", "DIRECT", VISITOR)));
    }

    @Test void oneVisitorCannotFloodTheCount() {
        when(db.queryForObject(startsWith("SELECT salt"), eq(String.class), any())).thenReturn("s".repeat(64));
        int stored = 0;
        for (int i = 0; i < VisitService.VIEWS_PER_HOUR + 20; i++)
            if (visits.record(new PageViewRequest("/", "DIRECT", VISITOR))) stored++;
        assertEquals(VisitService.VIEWS_PER_HOUR, stored);
    }

    @Test void periodIsLimited() {
        assertThrows(IllegalArgumentException.class, () -> visits.statistics(0));
        assertThrows(IllegalArgumentException.class, () -> visits.statistics(91));
    }
}
