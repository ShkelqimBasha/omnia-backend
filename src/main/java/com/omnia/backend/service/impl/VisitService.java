package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.PageViewRequest;
import com.omnia.backend.dto.response.VisitStatisticsResponse;
import com.omnia.backend.security.throttle.RateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Visits of the public web pages: one row per opened page, with no personal data.
 *
 * A visitor is a hash that holds for one calendar day (Europe/Tirane): SHA-256 of the day's random
 * salt and the key the web sends. Only the current day's salt is kept, so older hashes cannot be
 * recomputed. Recording never fails the caller: anything invalid is dropped silently.
 */
@Service
public class VisitService {

    public static final Set<String> SOURCES =
            Set.of("INSTAGRAM", "TIKTOK", "FACEBOOK", "GOOGLE", "DIRECT", "OTHER", "INTERNAL");

    static final int MAX_PATH = 200;
    /* Views one visitor can record per hour; more is a loop or a script, not a person. */
    static final int VIEWS_PER_HOUR = 300;
    static final int KEEP_DAYS = 400;
    static final int TOP = 10;
    /*
     * A tap on "Telefono" or "WhatsApp" is recorded by the web like a page, under an address no page
     * has: /klikim/whatsapp/shitesi/7. Such rows are contacts, not page views.
     */
    static final String TAP_PATHS = "/klikim/%";
    static final int MAX_CONTACTS = 200;

    private static final Logger log = LoggerFactory.getLogger(VisitService.class);
    private static final ZoneId TIRANA = ZoneId.of("Europe/Tirane");
    /*
     * The panels (staff work), what is not a page, and a person's own pages: their addresses can
     * hold an order number or a one-time code, which has no place in statistics.
     */
    private static final List<String> NOT_COUNTED = List.of(
            "/paneli", "/api", "/_next", "/offline", "/llogaria", "/porosite", "/mesazhet", "/njoftimet",
            "/pagesa", "/verifiko", "/hyr/verifiko", "/hyr/shtuar", "/fjalekalimi", "/fshi-llogarine");
    private static final Pattern PATH = Pattern.compile("^/[\\p{L}\\p{N}/_.~%-]*$");
    private static final Pattern PRODUCT = Pattern.compile("^/produkt/(\\d{1,18})$");
    private static final Pattern VISITOR = Pattern.compile("^[0-9a-f]{32,64}$");

    private final JdbcTemplate db;
    private final RateLimiter limiter;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    private volatile LocalDate saltDay;
    private volatile String salt;

    @org.springframework.beans.factory.annotation.Autowired
    public VisitService(JdbcTemplate db, RateLimiter limiter) {
        this(db, limiter, Clock.systemUTC());
    }

    VisitService(JdbcTemplate db, RateLimiter limiter, Clock clock) {
        this.db = db;
        this.limiter = limiter;
        this.clock = clock;
    }

    /** The page a visit is stored under, or null when it is not a public page worth counting. */
    static String cleanPath(String raw) {
        if (raw == null) return null;
        String path = raw.trim();
        int cut = indexOfAny(path, '?', '#');
        if (cut >= 0) path = path.substring(0, cut);
        if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (path.isEmpty() || path.length() > MAX_PATH || !PATH.matcher(path).matches()) return null;
        for (String prefix : NOT_COUNTED)
            if (path.equals(prefix) || path.startsWith(prefix + "/")) return null;
        return path;
    }

    static Long productIdOf(String path) {
        Matcher m = PRODUCT.matcher(path);
        return m.matches() ? Long.valueOf(m.group(1)) : null;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int indexOfAny(String text, char a, char b) {
        int i = text.indexOf(a), j = text.indexOf(b);
        return i < 0 ? j : j < 0 ? i : Math.min(i, j);
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TIRANA));
    }

    /** Records one opened page. Returns whether a row was written. */
    public boolean record(PageViewRequest request) {
        try {
            if (request == null) return false;
            String path = cleanPath(request.path());
            String source = request.source() == null ? "" : request.source().trim().toUpperCase();
            String visitor = request.visitor() == null ? "" : request.visitor().trim().toLowerCase();
            if (path == null || !SOURCES.contains(source) || !VISITOR.matcher(visitor).matches()) return false;

            LocalDate day = today();
            String hash = sha256(saltOf(day) + visitor);
            if (!limiter.tryAcquire("visit:" + hash, VIEWS_PER_HOUR, Duration.ofHours(1))) return false;

            db.update(
                    "INSERT INTO page_views (day, viewed_at, visitor_hash, path, product_id, source) VALUES (?,?,?,?,?,?)",
                    java.sql.Date.valueOf(day),
                    LocalDateTime.now(clock.withZone(ZoneOffset.UTC)),
                    hash, path, productIdOf(path), source);
            return true;
        } catch (RuntimeException e) {
            // Statistics must never break a page.
            log.warn("Page view not recorded: {}", e.toString());
            return false;
        }
    }

    /** The day's salt: created on the first visit of the day, shared through the database. */
    private String saltOf(LocalDate day) {
        if (day.equals(saltDay) && salt != null) return salt;
        synchronized (this) {
            if (day.equals(saltDay) && salt != null) return salt;
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            java.sql.Date sqlDay = java.sql.Date.valueOf(day);
            db.update("INSERT IGNORE INTO visit_salts (day, salt) VALUES (?,?)", sqlDay, HexFormat.of().formatHex(bytes));
            String stored = db.queryForObject("SELECT salt FROM visit_salts WHERE day=?", String.class, sqlDay);
            // Older salts go: without them yesterday's hashes cannot be rebuilt from a guess.
            db.update("DELETE FROM visit_salts WHERE day<?", sqlDay);
            salt = stored;
            saltDay = day;
            return stored;
        }
    }

    /** Old rows are of no use to the overview (its longest period is 90 days). */
    @Scheduled(fixedDelayString = "${omnia.visits.cleanup-ms:86400000}", initialDelayString = "${omnia.visits.cleanup-initial-ms:600000}")
    public void cleanup() {
        try {
            db.update("DELETE FROM page_views WHERE day<?", java.sql.Date.valueOf(today().minusDays(KEEP_DAYS)));
        } catch (RuntimeException e) {
            log.warn("Old page views not removed: {}", e.toString());
        }
    }

    public VisitStatisticsResponse statistics(int days) {
        if (days < 1 || days > 90) throw new IllegalArgumentException("days must be between 1 and 90");
        LocalDate today = today();
        LocalDate from = today.minusDays(days - 1L);
        java.sql.Date sqlToday = java.sql.Date.valueOf(today), sqlFrom = java.sql.Date.valueOf(from);

        LocalDateTime first = db.queryForObject("SELECT MIN(viewed_at) FROM page_views", LocalDateTime.class);

        Map<LocalDate, long[]> perDay = new HashMap<>();
        db.query(
                "SELECT day, COUNT(DISTINCT visitor_hash), COUNT(*) FROM page_views"
                        + " WHERE day>=? AND day<=? AND path NOT LIKE '" + TAP_PATHS + "' GROUP BY day",
                rs -> { perDay.put(rs.getDate(1).toLocalDate(), new long[]{rs.getLong(2), rs.getLong(3)}); },
                sqlFrom, sqlToday);
        List<VisitStatisticsResponse.Day> daily = new ArrayList<>();
        long visitors = 0, views = 0;
        for (LocalDate d = from; !d.isAfter(today); d = d.plusDays(1)) {
            long[] row = perDay.getOrDefault(d, new long[]{0, 0});
            daily.add(new VisitStatisticsResponse.Day(d, row[0], row[1]));
            visitors += row[0];
            views += row[1];
        }
        long[] now = perDay.getOrDefault(today, new long[]{0, 0});

        List<VisitStatisticsResponse.Page> pages = db.query(
                "SELECT path, COUNT(DISTINCT day, visitor_hash) v, COUNT(*) n FROM page_views"
                        + " WHERE day>=? AND day<=? AND product_id IS NULL AND path NOT LIKE '" + TAP_PATHS + "'"
                        + " GROUP BY path ORDER BY n DESC, path LIMIT " + TOP,
                (rs, i) -> new VisitStatisticsResponse.Page(rs.getString(1), rs.getLong(2), rs.getLong(3)),
                sqlFrom, sqlToday);

        List<VisitStatisticsResponse.Page> contacts = db.query(
                "SELECT path, COUNT(DISTINCT day, visitor_hash) v, COUNT(*) n FROM page_views"
                        + " WHERE day>=? AND day<=? AND path LIKE '" + TAP_PATHS + "'"
                        + " GROUP BY path ORDER BY n DESC, path LIMIT " + MAX_CONTACTS,
                (rs, i) -> new VisitStatisticsResponse.Page(rs.getString(1), rs.getLong(2), rs.getLong(3)),
                sqlFrom, sqlToday);

        List<VisitStatisticsResponse.ProductViews> products = db.query(
                "SELECT t.product_id, p.name, o.name, t.v, t.n FROM ("
                        + "SELECT product_id, COUNT(DISTINCT day, visitor_hash) v, COUNT(*) n FROM page_views"
                        + " WHERE day>=? AND day<=? AND product_id IS NOT NULL GROUP BY product_id"
                        + " ORDER BY n DESC, product_id LIMIT " + TOP + ") t"
                        + " LEFT JOIN products p ON p.id=t.product_id"
                        + " LEFT JOIN organizations o ON o.id=p.organization_id"
                        + " ORDER BY t.n DESC, t.product_id",
                (rs, i) -> new VisitStatisticsResponse.ProductViews(
                        rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5)),
                sqlFrom, sqlToday);

        List<VisitStatisticsResponse.Source> sources = db.query(
                "SELECT source, COUNT(DISTINCT day, visitor_hash) v FROM page_views"
                        + " WHERE day>=? AND day<=? AND source<>'INTERNAL' AND path NOT LIKE '" + TAP_PATHS + "'"
                        + " GROUP BY source ORDER BY v DESC, source",
                (rs, i) -> new VisitStatisticsResponse.Source(rs.getString(1), rs.getLong(2)),
                sqlFrom, sqlToday);

        // Orders of the same days, but never from before the first recorded visit: those buyers were
        // not counted as visitors. Admins are left out, as their visits are. Times are UTC.
        long[] orders = {0};
        Set<String> buyerDays = new HashSet<>();
        if (first != null) {
            LocalDateTime start = from.atStartOfDay(TIRANA).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
            if (first.isAfter(start)) start = first;
            db.query(
                    // A guest buyer is told apart by phone.
                    "SELECT COALESCE(CAST(o.user_id AS CHAR), o.shipping_phone), o.created_at FROM orders o LEFT JOIN users u ON u.id=o.user_id"
                            + " LEFT JOIN roles r ON r.id=u.role_id"
                            + " WHERE o.created_at>=? AND (r.name IS NULL OR r.name NOT IN ('ADMIN','SUPER_ADMIN'))",
                    rs -> {
                        orders[0]++;
                        LocalDate day = rs.getObject(2, LocalDateTime.class).atOffset(ZoneOffset.UTC)
                                .atZoneSameInstant(TIRANA).toLocalDate();
                        buyerDays.add(rs.getString(1) + "@" + day);
                    },
                    start);
        }

        return new VisitStatisticsResponse(
                days, first == null ? null : first.atOffset(ZoneOffset.UTC).atZoneSameInstant(TIRANA).toLocalDate(),
                now[0], now[1], visitors, views, orders[0], buyerDays.size(), daily, pages, products, sources, contacts);
    }
}
