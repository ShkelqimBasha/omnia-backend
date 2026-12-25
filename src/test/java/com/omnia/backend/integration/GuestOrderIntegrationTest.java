package com.omnia.backend.integration;

import tools.jackson.databind.JsonNode;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ordering without an account, on real MySQL. Not @Transactional: every request commits as in production. */
class GuestOrderIntegrationTest extends AbstractIntegrationTest {

    private static final String ADMIN = "go-admin@example.com";
    private static final String OWNER = "go-owner@example.com";
    private static final String OTHER = "go-other@example.com";
    private static final AtomicInteger IP = new AtomicInteger(1);

    @Autowired private CategoryRepository categoryRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private OrganizationMemberRepository memberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JdbcTemplate jdbc;

    private Category category;
    private Organization shop;
    private long product;
    /** A new visitor address per test: the per-IP limit lives in memory across tests. */
    private String ip;

    @BeforeEach
    void setUp() throws Exception {
        deleteOrderData();
        ip = "203.0.113." + IP.getAndIncrement();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        ensureUser(ADMIN, "go_admin", "ADMIN");
        ensureUser(OTHER, "go_other", "USER");
        User owner = ensureUser(OWNER, "go_owner", "USER");
        shop = organizationRepository.save(Organization.builder().name("Dyqan " + suffix).slug("dyqan-" + suffix)
                .status(OrganizationStatus.ACTIVE).businessEmail("dyqan-" + suffix + "@example.com").build());
        memberRepository.save(OrganizationMember.builder().organization(shop).user(owner)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        category = categoryRepository.save(Category.builder().name("Kategori " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.GENERAL).build());
        product = body(mockMvc.perform(as(ADMIN, post("/api/products")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Atlete\",\"price\":20.00,\"stock\":50,\"categoryId\":" + category.getId()
                                + ",\"organizationId\":" + shop.getId() + "}"))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    @AfterEach
    void tearDown() {
        deleteOrderData();
        jdbc.update("DELETE FROM notification_inbox WHERE organization_id = ?", shop.getId());
        jdbc.update("DELETE FROM products WHERE id = ?", product);
        jdbc.update("DELETE FROM admin_action_log WHERE actor_id = (SELECT id FROM users WHERE email = ?)", ADMIN);
        jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", shop.getId());
        organizationRepository.deleteById(shop.getId());
        categoryRepository.deleteById(category.getId());
    }

    private User ensureUser(String email, String username, String role) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.saveAndFlush(User.builder()
                .firstName("Test").lastName(username).username(username).email(email).passwordHash("hash")
                .role(roleRepository.findByName(role).orElseThrow()).emailVerified(true).build()));
    }

    private MockHttpServletRequestBuilder as(String email, MockHttpServletRequestBuilder request) {
        return request.with(user(email).roles(ADMIN.equals(email) ? "ADMIN" : "USER"));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private ResultActions order(String key, String phone, String extra) throws Exception {
        return mockMvc.perform(post("/api/guest-orders").header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"requestKey\":\"" + key + "\",\"name\":\"Ana Test\",\"phone\":\"" + phone
                        + "\",\"city\":\"Tiranë\",\"address\":\"Rruga e Provës 1\"" + extra
                        + ",\"items\":[{\"productId\":" + product + ",\"quantity\":1}]}"));
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private int stock() {
        return jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, product);
    }

    @Test
    void aGuestOrdersAndTheShopHandlesItLikeAnyOther() throws Exception {
        JsonNode placed = body(order(key(), "069 123 4567", "").andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").isEmpty())
                .andExpect(jsonPath("$.orders[0].paymentMethod").value("CASH_ON_DELIVERY")));
        long id = placed.at("/orders/0/id").asLong();
        assertEquals(49, stock());

        // The shop sees the full contact, and the notice about it.
        String orders = "/api/organizations/" + shop.getId() + "/orders";
        mockMvc.perform(as(OWNER, get(orders))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].shippingName").value("Ana Test"))
                .andExpect(jsonPath("$[0].shippingPhone").value("+355691234567"))
                .andExpect(jsonPath("$[0].shippingAddress").value("Rruga e Provës 1, Tiranë"))
                .andExpect(jsonPath("$[0].shippingEmail").value(""));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox n JOIN users u ON u.id = n.recipient_id"
                + " WHERE u.email = ? AND n.kind = 'ORDER_CREATED' AND n.target_id = ?", Integer.class, OWNER, id));
        mockMvc.perform(get("/api/admin/orders").with(user(ADMIN).roles("SUPER_ADMIN"))).andExpect(status().isOk());

        // A buyer without an account is a customer too (known by the phone).
        mockMvc.perform(as(OWNER, get("/api/organizations/" + shop.getId() + "/statistics")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.activeCustomers").value(1));
        mockMvc.perform(as(OWNER, get("/api/organizations/" + shop.getId() + "/report")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.report.metrics.users.current").value(1));
        mockMvc.perform(get("/api/admin/statistics").with(user(ADMIN).roles("SUPER_ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.activeCustomers").value(1));

        // Confirmed, then cancelled by the shop: the stock comes back.
        mockMvc.perform(as(OWNER, patch(orders + "/" + id + "/status")).param("status", "CONFIRMED")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CONFIRMED\"}")).andExpect(status().isOk());
        mockMvc.perform(as(OWNER, patch(orders + "/" + id + "/status")).param("status", "CANCELLED")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CANCELLED\"}")).andExpect(status().isOk());
        assertEquals(50, stock());
    }

    @Test
    void theLinkShowsTheOrderWithoutTheBuyersContact() throws Exception {
        String reference = body(order(key(), "0691234567", ",\"email\":\"ana@example.com\"")
                .andExpect(status().isCreated())).get("checkoutReference").asText();
        mockMvc.perform(get("/api/guest-orders/" + reference)).andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[0].items[0].productName").value("Atlete"))
                .andExpect(jsonPath("$.orders[0].shippingPhone").value("••• 567"))
                .andExpect(content().string(not(containsString("Rruga e Provës"))))
                .andExpect(content().string(not(containsString("ana@example.com"))));
        mockMvc.perform(get("/api/guest-orders/" + UUID.randomUUID())).andExpect(status().isNotFound());

        // Nobody's account owns it, and an account's checkout is not readable this way.
        long id = jdbc.queryForObject("SELECT MAX(id) FROM orders", Long.class);
        assertEquals(500, mockMvc.perform(as(OTHER, get("/api/orders/" + id))).andReturn().getResponse().getStatus(),
                "same refusal as for another buyer's order");
        jdbc.update("UPDATE checkout_groups SET user_id = (SELECT id FROM users WHERE email = ?)", OTHER);
        mockMvc.perform(get("/api/guest-orders/" + reference)).andExpect(status().isNotFound());
    }

    @Test
    void aRepeatedRequestReturnsTheSameOrder() throws Exception {
        String key = key();
        String first = body(order(key, "0691234567", "").andExpect(status().isCreated())).get("checkoutReference").asText();
        String again = body(order(key, "0691234567", "").andExpect(status().isCreated())).get("checkoutReference").asText();
        assertEquals(first, again);
        assertEquals(49, stock());
    }

    @Test
    void threeOrdersADayPerPhoneHoweverItIsWritten() throws Exception {
        for (String phone : new String[]{"0691234567", "+355 69 123 4567", "00355691234567"})
            order(key(), phone, "").andExpect(status().isCreated());
        order(key(), "069-123-4567", "").andExpect(status().isTooManyRequests());
        assertEquals(47, stock());
        order(key(), "0681234567", "").andExpect(status().isCreated());
    }

    @Test
    void fiveOrdersAnHourPerAddress() throws Exception {
        for (int i = 0; i < 5; i++) order(key(), "069123450" + i, "").andExpect(status().isCreated());
        order(key(), "0691234509", "").andExpect(status().isTooManyRequests());
        ip = "198.51.100." + IP.getAndIncrement();
        order(key(), "0691234509", "").andExpect(status().isCreated());
    }

    @Test
    void refusedOrdersTakeNothing() throws Exception {
        order(key(), "0421234567", "").andExpect(status().isBadRequest());
        order("not-a-key", "0691234567", "").andExpect(status().isBadRequest());
        order(key(), "0691234567", ",\"email\":\"jo-email\"").andExpect(status().isBadRequest());
        jdbc.update("UPDATE products SET stock = 0 WHERE id = ?", product);
        order(key(), "0691234567", "").andExpect(status().is4xxClientError());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test
    void theDeliveryFeeFollowsTheCityAndTheOptionsTellIt() throws Exception {
        JsonNode standard = body(mockMvc.perform(get("/api/guest-orders/options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.expressSurcharge").value(5.0))
                .andExpect(jsonPath("$.standard.tiranaFeeLek").value(200))
                .andExpect(jsonPath("$.standard.otherCityFeeLek").value(500))
                .andExpect(jsonPath("$.standard.freeAboveLek").value(6000))).get("standard");
        mockMvc.perform(as(OTHER, get("/api/orders/checkout/delivery-options"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.expressSurcharge").value(5.0))
                .andExpect(jsonPath("$.standard.otherCityFeeLek").value(500));

        // "Tiranë" in order(): the Tirana fee, and the zone the buyer was shown agrees.
        order(key(), "0691234567", ",\"deliveryZone\":\"TIRANA\"").andExpect(status().isCreated())
                .andExpect(jsonPath("$.shippingFee").value(standard.get("tiranaFee").asDouble()));
        order(key(), "0691234567", ",\"deliveryZone\":\"OTHER\"").andExpect(status().isBadRequest());
        order(key(), "0691234567", ",\"deliveryZone\":\"MARS\"").andExpect(status().isBadRequest());

        String signedIn = "{\"shippingName\":\"Ana\",\"shippingEmail\":\"ana@example.com\",\"shippingPhone\":\"0691234567\","
                + "\"shippingAddress\":\"Rruga e Tiranës 5\",\"shippingCity\":\"Durrës\",\"deliveryZone\":\"OTHER\","
                + "\"items\":[{\"productId\":" + product + ",\"quantity\":1}]}";
        mockMvc.perform(as(OTHER, post("/api/orders/checkout")).contentType(MediaType.APPLICATION_JSON).content(signedIn))
                .andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.shippingFee").value(standard.get("otherCityFee").asDouble()))
                .andExpect(jsonPath("$.orders[0].shippingAddress").value("Rruga e Tiranës 5, Durrës"));
        assertEquals(48, stock());
    }

    @Test
    void onlyTheGuestPartsAreOpen() throws Exception {
        mockMvc.perform(get("/api/guest-orders/options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        mockMvc.perform(post("/api/orders/checkout/payment-options").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"productId\":" + product + ",\"quantity\":1}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/orders/checkout").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/orders/my")).andExpect(status().isUnauthorized());
    }
}
