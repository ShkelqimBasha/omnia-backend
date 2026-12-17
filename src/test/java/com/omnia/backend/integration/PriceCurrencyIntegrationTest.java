package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.catalog.LekPricing;
import com.omnia.backend.dto.request.CreateOrderItemRequest;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.dto.response.OrderResponse;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.OrganizationMember;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationMemberRole;
import com.omnia.backend.enums.OrganizationMemberStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationMemberRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.service.impl.ExchangeRates;
import com.omnia.backend.service.impl.SavedSearchAlertJob;
import com.omnia.backend.service.interfaces.OrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A price set in Lek or in euro, and the daily exchange rates, on real MySQL.
 * Lek-priced: the Lek amount never moves and the euro price follows the rate, to a whole euro.
 * Euro-priced: as always. Orders keep the Lek unit price and the rate of the day; totals stay euro.
 * The rates are never fetched here: the refresh runs with a stubbed fetcher.
 * Not @Transactional: every request commits as in production.
 */
class PriceCurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final String ADMIN = "pc-admin@example.com";
    private static final String OWNER = "pc-owner@example.com";
    private static final String BUYER = "pc-buyer@example.com";

    private static final String SEED_DATE = "2026-01-01 00:00:00.000000";

    @Autowired private CategoryRepository categoryRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private OrganizationMemberRepository memberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private OrderService orderService;
    @Autowired private ExchangeRates exchangeRates;
    @Autowired private SavedSearchAlertJob savedSearchAlerts;
    @Autowired private JdbcTemplate jdbc;
    @Value("${omnia.rates.enabled}") private boolean ratesEnabled;

    private Category general;
    private Organization seller;
    private String suffix;
    private final List<Long> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        ensureUser(ADMIN, "pc_admin", "ADMIN");
        User owner = ensureUser(OWNER, "pc_owner", "USER");
        ensureUser(BUYER, "pc_buyer", "USER");
        seller = organizationRepository.save(Organization.builder().name("Këpucari " + suffix)
                .slug("kepucari-" + suffix).status(OrganizationStatus.ACTIVE)
                .businessEmail("kepucari-" + suffix + "@example.com").build());
        memberRepository.save(OrganizationMember.builder().organization(seller).user(owner)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        general = categoryRepository.save(Category.builder().name("Atlete " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.GENERAL).build());
        seedRates();
    }

    @AfterEach
    void tearDown() {
        long buyer = userId(BUYER);
        jdbc.update("DELETE FROM cart_items WHERE cart_id IN (SELECT id FROM cart WHERE user_id = ?)", buyer);
        jdbc.update("DELETE FROM order_status_history WHERE order_id IN (SELECT id FROM orders WHERE user_id = ?)", buyer);
        jdbc.update("DELETE FROM orders WHERE user_id = ?", buyer);
        jdbc.update("DELETE FROM checkout_groups WHERE user_id = ?", buyer);
        jdbc.update("DELETE FROM favorites WHERE user_id = ?", buyer);
        jdbc.update("DELETE FROM notification_inbox WHERE recipient_id = ?", buyer);
        jdbc.update("DELETE FROM saved_searches WHERE user_id = ?", buyer);
        for (Long product : products) {
            jdbc.update("DELETE FROM notification_inbox WHERE target_type = 'PRODUCT' AND target_id = ?", product);
            jdbc.update("DELETE FROM products WHERE id = ?", product);
        }
        jdbc.update("DELETE FROM admin_action_log WHERE actor_id = ?", userId(ADMIN));
        jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", seller.getId());
        organizationRepository.deleteById(seller.getId());
        jdbc.update("DELETE FROM categories WHERE id = ?", general.getId());
        seedRates();
    }

    /** The rates of the migration, for this test and for the classes that run after it. */
    private void seedRates() {
        jdbc.update("DELETE FROM exchange_rates");
        for (Map.Entry<String, String> rate : Map.of("ALL", "89.9100", "USD", "1.0964", "GBP", "0.8371").entrySet()) {
            jdbc.update("INSERT INTO exchange_rates (code, rate, updated_at) VALUES (?, ?, ?)",
                    rate.getKey(), new BigDecimal(rate.getValue()), SEED_DATE);
        }
    }

    private User ensureUser(String email, String username, String role) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.saveAndFlush(User.builder()
                .firstName("Test").lastName(username).username(username).email(email).passwordHash("hash")
                .role(roleRepository.findByName(role).orElseThrow()).emailVerified(true).build()));
    }

    private long userId(String email) {
        return userRepository.findByEmail(email).orElseThrow().getId();
    }

    private ResultActions as(String email, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(user(email).roles(ADMIN.equals(email) ? "ADMIN" : "USER")));
    }

    private ResultActions json(String email, MockHttpServletRequestBuilder request, String body) throws Exception {
        return as(email, request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    /** A product of the shop in the test category; "fields" are the price fields, e.g. {@code "price":20.00}. */
    private String productJson(String name, String fields) {
        return "{\"name\":\"" + name + "\",\"stock\":5,\"categoryId\":" + general.getId()
                + ",\"organizationId\":" + seller.getId() + (fields.isEmpty() ? "" : "," + fields) + "}";
    }

    private long create(String name, String fields) throws Exception {
        long id = body(json(ADMIN, post("/api/products"), productJson(name, fields))
                .andExpect(status().isCreated())).get("id").asLong();
        products.add(id);
        return id;
    }

    private long lek(String name, String priceLek, String discountLek) throws Exception {
        return create(name, "\"priceCurrency\":\"ALL\",\"priceLek\":" + priceLek
                + (discountLek == null ? "" : ",\"discountPriceLek\":" + discountLek));
    }

    private Map<String, Object> stored(long product) {
        return jdbc.queryForMap("SELECT price, discount_price, price_currency, price_lek, discount_price_lek,"
                + " DATE_FORMAT(updated_at, '%Y%m%d%H%i%s') AS stamp FROM products WHERE id = ?", product);
    }

    private void assertStored(long product, String currency, String price, String discount,
                              String priceLek, String discountLek) {
        Map<String, Object> row = stored(product);
        assertEquals(currency, row.get("price_currency"));
        assertEquals(amount(price), row.get("price"));
        assertEquals(amount(discount), row.get("discount_price"));
        assertEquals(amount(priceLek), row.get("price_lek"));
        assertEquals(amount(discountLek), row.get("discount_price_lek"));
    }

    private static BigDecimal amount(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static String answer(String all) {
        return "{\"result\":\"success\",\"base_code\":\"EUR\",\"rates\":{\"EUR\":1,\"ALL\":" + all
                + ",\"USD\":1.0692,\"GBP\":0.8372,\"CHF\":0.94}}";
    }

    private BigDecimal storedRate(String code) {
        return jdbc.queryForObject("SELECT rate FROM exchange_rates WHERE code = ?", BigDecimal.class, code);
    }

    private static String checkout(String items) {
        return "{\"shippingName\":\"Ana\",\"shippingEmail\":\"ana@example.com\",\"shippingPhone\":\"+355690000000\","
                + "\"shippingAddress\":\"Rruga e Kavajës, Tiranë\",\"items\":[" + items + "]}";
    }

    // ------------------------------------------------------------------ rounding

    @Test
    void aLekPriceBecomesAWholeEuroHalfUpAndAtLeastOne() {
        assertEquals(new BigDecimal("68.00"), LekPricing.wholeEuro(new BigDecimal("67.8")));
        assertEquals(new BigDecimal("67.00"), LekPricing.wholeEuro(new BigDecimal("67.4")));
        assertEquals(new BigDecimal("68.00"), LekPricing.wholeEuro(new BigDecimal("67.5")));
        assertEquals(new BigDecimal("1.00"), LekPricing.wholeEuro(new BigDecimal("0.20")));
        assertEquals(new BigDecimal("68.00"), LekPricing.euroPrice(new BigDecimal("6100"), new BigDecimal("89.9100")));

        BigDecimal rate = new BigDecimal("89.9100");
        // The whole euro when it is below the price.
        assertEquals(new BigDecimal("56.00"), LekPricing.euroDiscount(new BigDecimal("5000"), rate, new BigDecimal("68.00")));
        // 138 Lek = 1.53 €, a whole 2 € would not be below the price of 2 €: to the cent.
        assertEquals(new BigDecimal("1.53"), LekPricing.euroDiscount(new BigDecimal("138"), rate, new BigDecimal("2.00")));
        // 90 Lek = 1.00 €, not below the price of 1 € either way: one cent under it.
        assertEquals(new BigDecimal("0.99"), LekPricing.euroDiscount(new BigDecimal("90"), rate, new BigDecimal("1.00")));
        assertNull(LekPricing.euroDiscount(null, rate, new BigDecimal("68.00")));
    }

    // ------------------------------------------------------------------ rates

    @Test
    void ratesArePublicWithTheSeedAndCachedForAnHour() throws Exception {
        mockMvc.perform(get("/api/rates"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, public"))
                .andExpect(jsonPath("$.base").value("EUR"))
                .andExpect(jsonPath("$.rates.EUR").value(1))
                .andExpect(jsonPath("$.rates.ALL").value(89.91))
                .andExpect(jsonPath("$.rates.USD").value(1.0964))
                .andExpect(jsonPath("$.rates.GBP").value(0.8371))
                .andExpect(jsonPath("$.rates.length()").value(4))
                .andExpect(jsonPath("$.updatedAt").value("2026-01-01T00:00:00Z"));
    }

    @Test
    void anAnswerIsUsedOnlyWhenItIsASuccessWithAllThreeRatesNearTheSeed() {
        Map<String, BigDecimal> rates = exchangeRates.parse(answer("89.31824"));
        assertEquals(List.of("ALL", "USD", "GBP"), List.copyOf(rates.keySet()));
        assertEquals(new BigDecimal("89.3182"), rates.get("ALL"));
        assertEquals(new BigDecimal("1.0692"), rates.get("USD"));
        assertEquals(new BigDecimal("0.8372"), rates.get("GBP"));
        // The edges of +-25% of 89.91.
        assertNotNull(exchangeRates.parse(answer("67.4325")));
        assertNotNull(exchangeRates.parse(answer("112.3875")));

        for (String bad : List.of(
                "", "not json", "[]", "{}", "null",
                "{\"result\":\"error\",\"error-type\":\"quota-reached\"}",
                answer("89.3182").replace("\"success\"", "\"error\""),
                answer("89.3182").replace("\"result\":\"success\",", ""),
                "{\"result\":\"success\"}",
                "{\"result\":\"success\",\"rates\":{\"ALL\":89.3,\"USD\":1.07}}",
                answer("\"89.3182\""), answer("null"), answer("true"),
                answer("67.43"), answer("112.39"), answer("0"), answer("-89.3"), answer("8931.82"),
                answer("89.3182").replace("1.0692", "1.50"),
                answer("89.3182").replace("0.8372", "0.50"))) {
            assertNull(exchangeRates.parse(bad), bad);
        }
    }

    @Test
    void aRefreshStoresTheRatesAndAFailedOneKeepsTheStoredOnes() throws Exception {
        assertFalse(ratesEnabled, "the rates job is off in tests");
        // Off: the real source is never asked.
        assertFalse(exchangeRates.refresh());
        exchangeRates.scheduled();
        assertEquals(new BigDecimal("89.9100"), storedRate("ALL"));

        AtomicInteger asked = new AtomicInteger();
        assertTrue(exchangeRates.refresh(() -> {
            asked.incrementAndGet();
            return answer("89.3182");
        }));
        assertEquals(1, asked.get());
        assertEquals(new BigDecimal("89.3182"), storedRate("ALL"));
        assertEquals(new BigDecimal("1.0692"), storedRate("USD"));
        assertEquals(new BigDecimal("0.8372"), storedRate("GBP"));
        assertEquals(new BigDecimal("89.3182"), exchangeRates.lekRate());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM exchange_rates"
                + " WHERE updated_at > DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 MINUTE)", Integer.class));
        JsonNode rates = body(mockMvc.perform(get("/api/rates")).andExpect(status().isOk())
                .andExpect(jsonPath("$.rates.ALL").value(89.3182))
                .andExpect(jsonPath("$.rates.USD").value(1.0692))
                .andExpect(jsonPath("$.rates.GBP").value(0.8372)));
        assertFalse(rates.get("updatedAt").asText().startsWith("2026-01-01"));

        // Down, a refusal, nonsense, a rate far from the seed: false, no exception, the rates stay.
        assertFalse(exchangeRates.refresh(() -> {
            throw new java.io.IOException("timeout");
        }));
        assertFalse(exchangeRates.refresh(() -> {
            throw new IllegalStateException("HTTP 429");
        }));
        assertFalse(exchangeRates.refresh(() -> null));
        assertFalse(exchangeRates.refresh(() -> "<html>"));
        assertFalse(exchangeRates.refresh(() -> "{\"result\":\"error\"}"));
        assertFalse(exchangeRates.refresh(() -> answer("140.00")));
        assertFalse(exchangeRates.refresh(() -> answer("89.50").replace("1.0692", "\"x\"")));
        assertEquals(new BigDecimal("89.3182"), storedRate("ALL"));
        assertEquals(new BigDecimal("1.0692"), storedRate("USD"));
        assertEquals(new BigDecimal("0.8372"), storedRate("GBP"));
    }

    // ------------------------------------------------------------------ write

    @Test
    void aPriceInLekIsKeptAsTypedAndItsEuroValueIsAWholeEuro() throws Exception {
        // 6100 Lek / 89.91 = 67.85 -> 68 €; 5000 Lek = 55.61 -> 56 €. The euro price sent is ignored.
        JsonNode created = body(json(ADMIN, post("/api/products"), productJson("Atlete " + suffix,
                "\"priceCurrency\":\"ALL\",\"priceLek\":6100,\"discountPriceLek\":5000,\"price\":999.99,\"discountPrice\":1.00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceCurrency").value("ALL"))
                .andExpect(jsonPath("$.priceLek").value(6100.0))
                .andExpect(jsonPath("$.discountPriceLek").value(5000.0))
                .andExpect(jsonPath("$.price").value(68.0))
                .andExpect(jsonPath("$.discountPrice").value(56.0))
                .andExpect(jsonPath("$.priceOnRequest").value(false))
                .andExpect(jsonPath("$.purchasable").value(true)));
        long shoe = created.get("id").asLong();
        products.add(shoe);
        assertStored(shoe, "ALL", "68.00", "56.00", "6100.00", "5000.00");

        // The same in every read.
        mockMvc.perform(get("/api/products/{id}", shoe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("ALL"))
                .andExpect(jsonPath("$.priceLek").value(6100.0))
                .andExpect(jsonPath("$.discountPriceLek").value(5000.0))
                .andExpect(jsonPath("$.price").value(68.0))
                .andExpect(jsonPath("$.discountPrice").value(56.0));
        mockMvc.perform(get("/api/products").param("categoryId", general.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].priceCurrency").value("ALL"))
                .andExpect(jsonPath("$.content[0].priceLek").value(6100.0))
                .andExpect(jsonPath("$.content[0].price").value(68.0));
        as(BUYER, post("/api/favorites/{id}", shoe)).andExpect(status().isCreated());
        as(BUYER, get("/api/favorites")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].priceCurrency").value("ALL"))
                .andExpect(jsonPath("$[0].priceLek").value(6100.0))
                .andExpect(jsonPath("$[0].discountPriceLek").value(5000.0))
                .andExpect(jsonPath("$[0].price").value(68.0))
                .andExpect(jsonPath("$[0].discountPrice").value(56.0));

        // Filters and sorting keep using the euro price.
        mockMvc.perform(get("/api/products").param("categoryId", general.getId().toString())
                        .param("minPrice", "60").param("maxPrice", "68"))
                .andExpect(jsonPath("$.content.length()").value(1));
        mockMvc.perform(get("/api/products").param("categoryId", general.getId().toString())
                        .param("minPrice", "69"))
                .andExpect(jsonPath("$.content.length()").value(0));

        // Without a discount; a small price is at least 1 €; a discount that rounds onto the price stays below it.
        long plain = lek("Çorape " + suffix, "3000.50", null);
        assertStored(plain, "ALL", "33.00", null, "3000.50", null);
        long cheap = lek("Lidhëse " + suffix, "30", null);
        assertStored(cheap, "ALL", "1.00", null, "30.00", null);
        long close = lek("Shtroje " + suffix, "140", "138");
        assertStored(close, "ALL", "2.00", "1.53", "140.00", "138.00");
        long closest = lek("Furçë " + suffix, "100", "90");
        assertStored(closest, "ALL", "1.00", "0.99", "100.00", "90.00");
    }

    @Test
    void aPriceInLekNeedsTheLekAmount() throws Exception {
        for (String[] bad : new String[][]{
                {"\"priceCurrency\":\"ALL\"", "priceLek", "must not be null"},
                {"\"priceCurrency\":\"ALL\",\"price\":68.00", "priceLek", "must not be null"},
                {"\"priceCurrency\":\"ALL\",\"priceLek\":0", "priceLek", "must be greater than 0"},
                {"\"priceCurrency\":\"ALL\",\"priceLek\":-5", "priceLek", "must be greater than 0"},
                {"\"priceCurrency\":\"ALL\",\"priceLek\":1000000000", "priceLek", "must be less than or equal to 999999999.99"},
                {"\"priceCurrency\":\"ALL\",\"priceLek\":6100,\"discountPriceLek\":0", "discountPriceLek", "must be greater than 0"},
                {"\"priceCurrency\":\"ALL\",\"priceLek\":6100,\"discountPriceLek\":6100", "discountPriceLek", "must be less than priceLek"},
                {"\"priceCurrency\":\"ALL\",\"priceLek\":6100,\"discountPriceLek\":7000", "discountPriceLek", "must be less than priceLek"},
                {"\"priceCurrency\":\"USD\",\"price\":68.00", "priceCurrency", "must be EUR or ALL"},
                {"\"priceCurrency\":\"all\",\"priceLek\":6100", "priceCurrency", "must be EUR or ALL"},
                // In euro the price is required as always, whatever Lek amount is sent.
                {"\"priceCurrency\":\"EUR\",\"priceLek\":6100", "price", "must not be null"},
                {"\"priceLek\":6100", "price", "must not be null"}}) {
            json(ADMIN, post("/api/products"), productJson("Atlete " + suffix, bad[0]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Validation failed"))
                    .andExpect(jsonPath("$.fieldErrors." + bad[1] + "[0]").value(bad[2]));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE category_id = ?",
                Integer.class, general.getId()));
    }

    @Test
    void aPriceInEuroIsAsBeforeAndUpdateSwitchesBetweenTheTwo() throws Exception {
        // Said or not said, euro is euro; a Lek amount sent with it is ignored.
        long vase = create("Vazo " + suffix, "\"price\":20.00,\"discountPrice\":15.00");
        assertStored(vase, "EUR", "20.00", "15.00", null, null);
        JsonNode created = body(json(ADMIN, post("/api/products"), productJson("Çantë " + suffix,
                "\"priceCurrency\":\"EUR\",\"price\":67.80,\"discountPrice\":50.40,\"priceLek\":1,\"discountPriceLek\":1"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceCurrency").value("EUR"))
                .andExpect(jsonPath("$.price").value(67.8))
                .andExpect(jsonPath("$.discountPrice").value(50.4)));
        long bag = created.get("id").asLong();
        products.add(bag);
        assertTrue(created.get("priceLek").isNull());
        assertTrue(created.get("discountPriceLek").isNull());
        assertStored(bag, "EUR", "67.80", "50.40", null, null);

        // Euro -> Lek.
        json(ADMIN, put("/api/products/{id}", bag), productJson("Çantë " + suffix,
                "\"priceCurrency\":\"ALL\",\"priceLek\":6100,\"price\":67.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("ALL"))
                .andExpect(jsonPath("$.priceLek").value(6100.0))
                .andExpect(jsonPath("$.price").value(68.0))
                .andExpect(jsonPath("$.discountPrice").doesNotExist());
        assertStored(bag, "ALL", "68.00", null, "6100.00", null);

        // A new Lek price and a Lek discount.
        json(ADMIN, put("/api/products/{id}", bag), productJson("Çantë " + suffix,
                "\"priceCurrency\":\"ALL\",\"priceLek\":5700,\"discountPriceLek\":5000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(63.0))
                .andExpect(jsonPath("$.discountPrice").value(56.0));
        assertStored(bag, "ALL", "63.00", "56.00", "5700.00", "5000.00");

        // Lek -> euro: the Lek amounts are gone.
        JsonNode euro = body(json(ADMIN, put("/api/products/{id}", bag), productJson("Çantë " + suffix,
                "\"priceCurrency\":\"EUR\",\"price\":63.40,\"priceLek\":5700"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("EUR"))
                .andExpect(jsonPath("$.price").value(63.4)));
        assertTrue(euro.get("priceLek").isNull());
        assertStored(bag, "EUR", "63.40", null, null, null);

        // Price on request wins over the currency: no price, no Lek amounts.
        json(ADMIN, put("/api/products/{id}", bag), productJson("Çantë " + suffix,
                "\"priceOnRequest\":true,\"priceCurrency\":\"ALL\",\"priceLek\":5700"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceOnRequest").value(true))
                .andExpect(jsonPath("$.priceCurrency").value("EUR"))
                .andExpect(jsonPath("$.price").value(0.0));
        assertStored(bag, "EUR", "0.00", null, null, null);
    }

    @Test
    void aClientThatDoesNotKnowTheCurrencyKeepsALekPriceUnlessItChangesThePrice() throws Exception {
        long shoe = lek("Atlete " + suffix, "6100", "5000");

        // The released app saves the product with the euro price it was given: nothing about the price changes.
        json(ADMIN, put("/api/products/{id}", shoe),
                "{\"name\":\"Atlete të reja " + suffix + "\",\"stock\":9,\"categoryId\":" + general.getId()
                        + ",\"organizationId\":" + seller.getId() + ",\"price\":68.0,\"discountPrice\":56.00}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Atlete të reja " + suffix))
                .andExpect(jsonPath("$.stock").value(9))
                .andExpect(jsonPath("$.priceCurrency").value("ALL"))
                .andExpect(jsonPath("$.priceLek").value(6100.0))
                .andExpect(jsonPath("$.discountPriceLek").value(5000.0))
                .andExpect(jsonPath("$.price").value(68.0))
                .andExpect(jsonPath("$.discountPrice").value(56.0));
        assertStored(shoe, "ALL", "68.00", "56.00", "6100.00", "5000.00");

        // It changes the discount: now it is a euro price.
        json(ADMIN, put("/api/products/{id}", shoe), productJson("Atlete " + suffix, "\"price\":68.00,\"discountPrice\":50.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("EUR"))
                .andExpect(jsonPath("$.price").value(68.0))
                .andExpect(jsonPath("$.discountPrice").value(50.0))
                .andExpect(jsonPath("$.priceLek").doesNotExist());
        assertStored(shoe, "EUR", "68.00", "50.00", null, null);

        // It drops the discount of a Lek-priced product: a euro price too.
        long other = lek("Sandale " + suffix, "6100", "5000");
        json(ADMIN, put("/api/products/{id}", other), productJson("Sandale " + suffix, "\"price\":68.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("EUR"));
        assertStored(other, "EUR", "68.00", null, null, null);

        // Without a discount: the same price keeps the Lek price, another price makes it a euro price.
        long third = lek("Çizme " + suffix, "6100", null);
        json(ADMIN, put("/api/products/{id}", third), productJson("Çizme " + suffix, "\"price\":68.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("ALL"));
        assertStored(third, "ALL", "68.00", null, "6100.00", null);
        json(ADMIN, put("/api/products/{id}", third), productJson("Çizme " + suffix, "\"price\":70.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceCurrency").value("EUR"))
                .andExpect(jsonPath("$.price").value(70.0));
        assertStored(third, "EUR", "70.00", null, null, null);

        // And a price is still required of it.
        json(ADMIN, put("/api/products/{id}", third), productJson("Çizme " + suffix, ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.price[0]").value("must not be null"));
    }

    // ------------------------------------------------------------------ daily recompute

    @Test
    void aNewRateMovesTheEuroOfLekPricesOnlyAndTellsNobody() throws Exception {
        long shoe = lek("Atlete " + suffix, "6100", "5000");
        long plain = lek("Çorape " + suffix, "3000", null);
        long vase = create("Vazo " + suffix, "\"priceCurrency\":\"EUR\",\"price\":67.80,\"discountPrice\":50.40");
        long clock = create("Orë " + suffix, "\"priceOnRequest\":true");
        for (long product : List.of(shoe, plain, vase)) {
            as(BUYER, post("/api/favorites/{id}", product)).andExpect(status().isCreated());
        }
        // A saved search with alerts that the cheaper price will match.
        json(BUYER, post("/api/saved-searches"), "{\"name\":\"Atlete nën 55\",\"filters\":{\"categoryId\":\""
                + general.getId() + "\",\"maxPrice\":\"55\"},\"alertsEnabled\":true}")
                .andExpect(status().is2xxSuccessful());
        String shoeStamp = (String) stored(shoe).get("stamp");
        Thread.sleep(1100); // products.updated_at has whole seconds

        // The Lek gets stronger: 6100 / 80 = 76.25 -> 76 €, 5000 / 80 = 62.5 -> 63 €, 3000 / 80 = 37.5 -> 38 €.
        assertTrue(exchangeRates.refresh(() -> answer("80")));
        assertStored(shoe, "ALL", "76.00", "63.00", "6100.00", "5000.00");
        assertStored(plain, "ALL", "38.00", null, "3000.00", null);
        assertStored(vase, "EUR", "67.80", "50.40", null, null);
        assertStored(clock, "EUR", "0.00", null, null, null);

        // And weaker: 6100 / 95 = 64.21 -> 64 €, 5000 / 95 = 52.63 -> 53 €, 3000 / 95 = 31.58 -> 32 €. Cheaper in euro.
        assertTrue(exchangeRates.refresh(() -> answer("95.00")));
        assertStored(shoe, "ALL", "64.00", "53.00", "6100.00", "5000.00");
        assertStored(plain, "ALL", "32.00", null, "3000.00", null);
        assertStored(vase, "EUR", "67.80", "50.40", null, null);
        assertEquals(shoeStamp, stored(shoe).get("stamp"), "not a seller edit: updated_at stays");

        mockMvc.perform(get("/api/products/{id}", shoe))
                .andExpect(jsonPath("$.priceCurrency").value("ALL"))
                .andExpect(jsonPath("$.priceLek").value(6100.0))
                .andExpect(jsonPath("$.discountPriceLek").value(5000.0))
                .andExpect(jsonPath("$.price").value(64.0))
                .andExpect(jsonPath("$.discountPrice").value(53.0));

        // Nobody is told: no price-drop notice to those who saved the product, no saved-search notice.
        savedSearchAlerts.runOnce();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox WHERE recipient_id = ?",
                Integer.class, userId(BUYER)));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox WHERE kind IN ('PRICE_DROP','SAVED_SEARCH')"
                + " AND target_id IN (?, ?, ?)", Integer.class, shoe, plain, vase));

        // Nothing to do when the rate is the same; the method the job uses can be called directly.
        assertEquals(0, exchangeRates.recomputeLekPrices());
        jdbc.update("UPDATE exchange_rates SET rate = 89.9100 WHERE code = 'ALL'");
        assertEquals(2, exchangeRates.recomputeLekPrices());
        assertStored(shoe, "ALL", "68.00", "56.00", "6100.00", "5000.00");
        assertStored(plain, "ALL", "33.00", null, "3000.00", null);

        // A refused answer recomputes nothing.
        assertFalse(exchangeRates.refresh(() -> answer("140")));
        assertStored(shoe, "ALL", "68.00", "56.00", "6100.00", "5000.00");

        // A seller who lowers the Lek price is still a price drop: 4000 Lek = 44.49 -> 44 €.
        json(ADMIN, put("/api/products/{id}", shoe), productJson("Atlete " + suffix,
                "\"priceCurrency\":\"ALL\",\"priceLek\":6100,\"discountPriceLek\":4000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.discountPrice").value(44.0));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox WHERE recipient_id = ? "
                + "AND kind = 'PRICE_DROP' AND target_id = ?", Integer.class, userId(BUYER), shoe));
    }

    // ------------------------------------------------------------------ orders

    @Test
    void anOrderKeepsTheLekUnitPriceAndTheRateAndItsTotalsStayEuro() throws Exception {
        long shoe = lek("Atlete " + suffix, "6100", "5000");   // 68 €, now 56 €
        long socks = lek("Çorape " + suffix, "3000", null);    // 33 €
        long vase = create("Vazo " + suffix, "\"price\":20.00"); // euro

        JsonNode placed = body(json(BUYER, post("/api/orders/checkout"), checkout(
                "{\"productId\":" + shoe + ",\"quantity\":2},{\"productId\":" + socks + ",\"quantity\":1},"
                        + "{\"productId\":" + vase + ",\"quantity\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderCount").value(1))
                // 2 x 56 + 33 + 20, in euro as always.
                .andExpect(jsonPath("$.subtotalAmount").value(165.0))
                .andExpect(jsonPath("$.orders[0].subtotalAmount").value(165.0))
                .andExpect(jsonPath("$.orders[0].lekRate").value(89.91)));
        JsonNode order = placed.get("orders").get(0);
        long orderId = order.get("id").asLong();
        assertItems(order, shoe, socks, vase);
        assertEquals(new BigDecimal("89.9100"),
                jdbc.queryForObject("SELECT lek_rate FROM orders WHERE id = ?", BigDecimal.class, orderId));
        assertEquals(new BigDecimal("5000.00"), jdbc.queryForObject(
                "SELECT unit_price_lek FROM order_items WHERE order_id = ? AND product_id = ?", BigDecimal.class, orderId, shoe));
        assertNull(jdbc.queryForObject(
                "SELECT unit_price_lek FROM order_items WHERE order_id = ? AND product_id = ?", BigDecimal.class, orderId, vase));

        // The rate and the product change afterwards: the order keeps what the buyer saw.
        assertTrue(exchangeRates.refresh(() -> answer("95")));
        json(ADMIN, put("/api/products/{id}", shoe), productJson("Atlete " + suffix,
                "\"priceCurrency\":\"ALL\",\"priceLek\":7000")).andExpect(status().isOk());

        // Buyer, seller and admin read the same.
        assertItems(body(as(BUYER, get("/api/orders/{id}", orderId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.lekRate").value(89.91))
                .andExpect(jsonPath("$.subtotalAmount").value(165.0))), shoe, socks, vase);
        assertItems(find(body(as(BUYER, get("/api/orders/my")).andExpect(status().isOk())), orderId), shoe, socks, vase);
        assertItems(find(body(as(OWNER, get("/api/organizations/{id}/orders", seller.getId()))
                .andExpect(status().isOk())), orderId), shoe, socks, vase);
        assertItems(find(body(mockMvc.perform(get("/api/admin/orders").with(user(ADMIN).roles("SUPER_ADMIN")))
                .andExpect(status().isOk())), orderId), shoe, socks, vase);

        // A new order is at the new rate and the new Lek price: 7000 / 95 = 73.68 -> 74 €.
        json(BUYER, post("/api/orders/checkout"), checkout("{\"productId\":" + shoe + ",\"quantity\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orders[0].lekRate").value(95.0))
                .andExpect(jsonPath("$.orders[0].subtotalAmount").value(74.0))
                .andExpect(jsonPath("$.orders[0].items[0].unitPrice").value(74.0))
                .andExpect(jsonPath("$.orders[0].items[0].unitPriceLek").value(7000.0));
    }

    @Test
    void theOrderServiceKeepsTheLekUnitPriceToo() throws Exception {
        long shoe = lek("Atlete " + suffix, "6100", null);
        long vase = create("Vazo " + suffix, "\"price\":20.00");
        List<CreateOrderItemRequest> items = new ArrayList<>();
        for (long product : List.of(shoe, vase)) {
            CreateOrderItemRequest item = new CreateOrderItemRequest();
            item.setProductId(product);
            item.setQuantity(1);
            items.add(item);
        }
        CreateOrderRequest request = CreateOrderRequest.builder().shippingName("Ana")
                .shippingEmail("ana@example.com").shippingPhone("+355690000000")
                .shippingAddress("Rruga e Kavajës, Tiranë").items(items).build();
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(BUYER, "n/a", "ROLE_USER"));
        OrderResponse order;
        try {
            order = orderService.createOrder(request);
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertEquals(new BigDecimal("89.9100"), order.getLekRate());
        assertEquals(0, new BigDecimal("88.00").compareTo(order.getSubtotalAmount()));
        assertEquals(2, order.getItems().size());
        for (var item : order.getItems()) {
            if (item.getProductId() == shoe) {
                assertEquals(new BigDecimal("6100.00"), item.getUnitPriceLek());
                assertEquals(0, new BigDecimal("68.00").compareTo(item.getUnitPrice()));
            } else {
                assertNull(item.getUnitPriceLek());
            }
        }
    }

    private static JsonNode find(JsonNode orders, long id) {
        for (JsonNode order : orders) {
            if (order.get("id").asLong() == id) return order;
        }
        throw new AssertionError("Order " + id + " is not in the list");
    }

    /** The first order of the test: 2 shoes at the Lek discount price, socks in Lek, a euro vase. */
    private static void assertItems(JsonNode order, long shoe, long socks, long vase) {
        assertEquals(0, new BigDecimal("89.91").compareTo(order.get("lekRate").decimalValue()));
        assertEquals(3, order.get("items").size());
        for (JsonNode item : order.get("items")) {
            long product = item.get("productId").asLong();
            if (product == shoe) {
                assertEquals(0, new BigDecimal("5000").compareTo(item.get("unitPriceLek").decimalValue()));
                assertEquals(0, new BigDecimal("56").compareTo(item.get("unitPrice").decimalValue()));
                assertEquals(0, new BigDecimal("112").compareTo(item.get("subtotal").decimalValue()));
                assertEquals(2, item.get("quantity").asInt());
            } else if (product == socks) {
                assertEquals(0, new BigDecimal("3000").compareTo(item.get("unitPriceLek").decimalValue()));
                assertEquals(0, new BigDecimal("33").compareTo(item.get("unitPrice").decimalValue()));
            } else {
                assertEquals(vase, product);
                assertTrue(item.get("unitPriceLek").isNull());
                assertEquals(0, new BigDecimal("20").compareTo(item.get("unitPrice").decimalValue()));
            }
        }
    }
}
