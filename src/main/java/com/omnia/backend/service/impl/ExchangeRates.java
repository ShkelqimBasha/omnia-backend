package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnia.backend.catalog.LekPricing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Daily exchange rates (units per 1 EUR) in {@code exchange_rates}: ALL, USD, GBP.
 *
 * <p>Once a day (and shortly after start when the stored rates are older than 24 h) the rates are
 * read from {@code omnia.rates.url}. An answer is used only when it says {@code "result":"success"}
 * and ALL, USD and GBP are all numbers within 25% of the seeded values; otherwise the stored rates
 * stay. After a refresh the euro prices of the Lek-priced products are recomputed
 * ({@link #recomputeLekPrices()}). Off with {@code omnia.rates.enabled=false}: then nothing is
 * ever fetched.
 */
@Component
public class ExchangeRates {

    private static final Logger LOG = LoggerFactory.getLogger(ExchangeRates.class);

    /** The seed of exchange_rates (V71); a fetched rate must be within {@link #TOLERANCE} of it. */
    static final Map<String, BigDecimal> SEED = seed();
    private static final BigDecimal TOLERANCE = new BigDecimal("0.25");
    private static final int MAX_AGE_HOURS = 24;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** Where the rates come from; returns the body of the answer. */
    @FunctionalInterface
    public interface Fetcher {
        String fetch() throws Exception;
    }

    /** The answer of GET /api/rates. */
    public record Rates(String base, Map<String, BigDecimal> rates, String updatedAt) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final String url;
    private final BigDecimal lekMargin;

    public ExchangeRates(JdbcTemplate jdbc, ObjectMapper json, PlatformTransactionManager transactions,
                         @Value("${omnia.rates.enabled:true}") boolean enabled,
                         @Value("${omnia.rates.url:https://open.er-api.com/v6/latest/EUR}") String url,
                         @Value("${omnia.rates.lek-margin:0}") BigDecimal lekMargin) {
        this.jdbc = jdbc;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
        this.enabled = enabled;
        this.url = url;
        this.lekMargin = lekMargin == null || lekMargin.signum() < 0 ? BigDecimal.ZERO : lekMargin;
    }

    private static Map<String, BigDecimal> seed() {
        Map<String, BigDecimal> seed = new LinkedHashMap<>();
        seed.put("ALL", LekPricing.SEED_RATE);
        seed.put("USD", new BigDecimal("1.0964"));
        seed.put("GBP", new BigDecimal("0.8371"));
        return java.util.Collections.unmodifiableMap(seed);
    }

    @Scheduled(fixedDelayString = "${omnia.rates.poll-ms:3600000}", initialDelayString = "${omnia.rates.initial-delay-ms:60000}")
    public void scheduled() {
        if (!enabled) return;
        try {
            if (stale()) refresh();
        } catch (RuntimeException e) {
            LOG.warn("Exchange rates check failed ({})", e.getClass().getSimpleName());
        }
    }

    /** True when a stored rate is missing or older than 24 h. */
    boolean stale() {
        Integer fresh = jdbc.queryForObject("SELECT COUNT(*) FROM exchange_rates WHERE code IN ('ALL','USD','GBP')"
                + " AND updated_at>DATE_SUB(UTC_TIMESTAMP(6),INTERVAL " + MAX_AGE_HOURS + " HOUR)", Integer.class);
        return fresh == null || fresh < SEED.size();
    }

    /** Reads the rates from {@code omnia.rates.url}; does nothing (false) when the job is off. */
    public boolean refresh() {
        return enabled && refresh(this::download);
    }

    /**
     * Stores the rates the fetcher answers and recomputes the Lek-priced products. Any failure or
     * an answer that is not acceptable leaves the stored rates as they are: false and one warning
     * line, never an exception.
     */
    public boolean refresh(Fetcher fetcher) {
        try {
            Map<String, BigDecimal> rates = parse(fetcher.fetch());
            if (rates == null) {
                LOG.warn("Exchange rates not refreshed: the answer was not usable; the stored rates stay");
                return false;
            }
            tx.executeWithoutResult(status -> rates.forEach((code, rate) -> jdbc.update(
                    "INSERT INTO exchange_rates(code,rate,updated_at) VALUES(?,?,UTC_TIMESTAMP(6))"
                            + " ON DUPLICATE KEY UPDATE rate=VALUES(rate),updated_at=VALUES(updated_at)", code, rate)));
            recomputeLekPrices();
            return true;
        } catch (Exception e) {
            LOG.warn("Exchange rates not refreshed ({}); the stored rates stay", e.getClass().getSimpleName());
            return false;
        }
    }

    private String download() throws Exception {
        HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT)
                .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalStateException("HTTP " + response.statusCode());
        return response.body();
    }

    /**
     * The rates of an answer ({@code {"result":"success","rates":{"ALL":89.3,"USD":1.07,"GBP":0.84,…}}}),
     * to 4 decimals; null when the answer is not a success or one of ALL, USD, GBP is missing, not
     * a number or more than 25% away from its seeded value.
     */
    public Map<String, BigDecimal> parse(String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (Exception e) {
            return null;
        }
        if (root == null || !root.path("result").isTextual() || !"success".equals(root.path("result").asText())) return null;
        Map<String, BigDecimal> rates = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> seeded : SEED.entrySet()) {
            JsonNode node = root.path("rates").path(seeded.getKey());
            if (!node.isNumber()) return null;
            BigDecimal rate = node.decimalValue().setScale(4, RoundingMode.HALF_UP);
            BigDecimal margin = seeded.getValue().multiply(TOLERANCE);
            if (rate.compareTo(seeded.getValue().subtract(margin)) < 0
                    || rate.compareTo(seeded.getValue().add(margin)) > 0) return null;
            rates.put(seeded.getKey(), rate);
        }
        return rates;
    }

    /** Lek per 1 EUR as stored now. */
    public BigDecimal lekRate() {
        List<BigDecimal> rate = jdbc.queryForList("SELECT rate FROM exchange_rates WHERE code='ALL'", BigDecimal.class);
        return rate.isEmpty() || rate.get(0) == null || rate.get(0).signum() <= 0 ? LekPricing.SEED_RATE : rate.get(0);
    }

    /**
     * Lek per 1 EUR used to turn a Lek price into its euro price: the stored rate less the
     * platform's margin (omnia.rates.lek-margin), as an exchange office counts a euro it takes.
     * With rate 87 and margin 1 a euro counts as 86 Lek, so the euro price comes out a little higher.
     */
    public BigDecimal pricingRate() {
        return pricingRate(lekRate(), lekMargin);
    }

    static BigDecimal pricingRate(BigDecimal rate, BigDecimal margin) {
        BigDecimal lowered = rate.subtract(margin);
        // A margin that would take half the rate or more is a configuration mistake: ignore it.
        return lowered.compareTo(rate.divide(BigDecimal.valueOf(2))) > 0 ? lowered : rate;
    }

    /** {@link #pricingRate()}; the seeded rate when there is no rates service (unit tests). */
    public static BigDecimal pricingRate(ExchangeRates rates) {
        return rates == null ? LekPricing.SEED_RATE : rates.pricingRate();
    }

    /** Lek per 1 EUR; the seeded rate when there is no rates service (unit tests). */
    public static BigDecimal lekRate(ExchangeRates rates) {
        return rates == null ? LekPricing.SEED_RATE : rates.lekRate();
    }

    /** The stored rates for clients: EUR first, then ALL, USD, GBP. */
    public Rates current() {
        Map<String, BigDecimal> stored = new LinkedHashMap<>();
        jdbc.query("SELECT code,rate FROM exchange_rates", row -> {
            stored.put(row.getString("code"), row.getBigDecimal("rate"));
        });
        Map<String, BigDecimal> rates = new LinkedHashMap<>();
        rates.put(LekPricing.EUR, BigDecimal.ONE);
        SEED.forEach((code, seeded) -> rates.put(code, stored.getOrDefault(code, seeded)));
        String updatedAt = jdbc.queryForObject(
                "SELECT DATE_FORMAT(MIN(updated_at),'%Y-%m-%dT%H:%i:%sZ') FROM exchange_rates WHERE code IN ('ALL','USD','GBP')",
                String.class);
        return new Rates(LekPricing.EUR, rates, updatedAt);
    }

    /**
     * Sets the euro price and discount price of every Lek-priced product from its Lek amounts at
     * the pricing rate (stored rate less the margin). This is not a seller edit: no notices are written and
     * {@code products.updated_at} stays. Returns the number of products whose euro price changed.
     */
    public int recomputeLekPrices() {
        BigDecimal rate = pricingRate();
        int changed = 0;
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT id,price,discount_price,price_lek,discount_price_lek FROM products"
                        + " WHERE price_currency='ALL' AND price_lek IS NOT NULL AND price_on_request=FALSE ORDER BY id")) {
            BigDecimal priceLek = (BigDecimal) row.get("price_lek");
            BigDecimal discountLek = (BigDecimal) row.get("discount_price_lek");
            BigDecimal price = LekPricing.euroPrice(priceLek, rate);
            BigDecimal discount = LekPricing.euroDiscount(discountLek, rate, price);
            if (same(price, (BigDecimal) row.get("price")) && same(discount, (BigDecimal) row.get("discount_price"))) continue;
            // Only while the Lek amounts are still the ones read (a seller may be editing the product).
            changed += jdbc.update("UPDATE products SET price=?,discount_price=?,updated_at=updated_at"
                            + " WHERE id=? AND price_currency='ALL' AND price_on_request=FALSE AND price_lek=? AND discount_price_lek<=>?",
                    price, discount, row.get("id"), priceLek, discountLek);
        }
        return changed;
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
