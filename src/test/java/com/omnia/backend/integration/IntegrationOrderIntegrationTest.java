package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.security.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Orders through the integration API: the feed of changes with its cursor, one order, and moving
 * an order to its next status; always and only for the token's own shop.
 */
class IntegrationOrderIntegrationTest extends AbstractIntegrationTest {

    private static final String ORDERS = "/api/integrations/v1/orders";
    private static final String CHANGES = ORDERS + "/changes";

    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> organizationIds = new ArrayList<>();
    private final List<Long> orderIds = new ArrayList<>();

    private User owner;
    private User otherOwner;
    private User buyer;
    private Organization shop;
    private Organization otherShop;
    private Category clothing;
    private String reader;
    private String writer;
    private long product;
    private long sizeM;

    @BeforeEach
    void setUp() throws Exception {
        owner = saveUser("USER", null);
        otherOwner = saveUser("USER", null);
        buyer = saveUser("USER", null);
        shop = saveShop();
        otherShop = saveShop();
        member(shop, owner);
        member(otherShop, otherOwner);
        clothing = categoryRepository.saveAndFlush(Category.builder().name("Orders " + UUID.randomUUID())
                .description("Category used by integration order tests").status(CategoryStatus.ACTIVE)
                .kind(CategoryKind.CLOTHING).build());
        jdbc.update("INSERT INTO organization_category_permissions(organization_id, category_id, can_create, can_update, "
                + "can_delete, status) VALUES(?,?,TRUE,TRUE,FALSE,'ACTIVE')", shop.getId(), clothing.getId());
        reader = token(owner, shop, "ORDERS_READ");
        writer = token(owner, shop, "ORDERS_READ", "ORDERS_WRITE");

        String products = token(owner, shop, "PRODUCTS_WRITE");
        JsonNode created = body(mockMvc.perform(put("/api/integrations/v1/products/TSHIRT")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + products).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bluzë\",\"description\":\"Një përshkrim i mjaftueshëm për produktin.\","
                                + "\"price\":15.00,\"categoryId\":" + clothing.getId()
                                + ",\"sizes\":[{\"value\":\"M\",\"stock\":5},{\"value\":\"L\",\"stock\":2}]}"))
                .andExpect(status().isCreated()).andReturn());
        product = created.get("id").asLong();
        sizeM = jdbc.queryForObject("SELECT id FROM product_variants WHERE product_id = ? AND variant_value = 'M'",
                Long.class, product);
    }

    @AfterEach
    void cleanUp() {
        for (Long orderId : orderIds) {
            jdbc.update("DELETE FROM order_status_history WHERE order_id = ?", orderId);
            jdbc.update("DELETE FROM payments WHERE order_id = ?", orderId);
            jdbc.update("DELETE FROM order_items WHERE order_id = ?", orderId);
            jdbc.update("DELETE FROM orders WHERE id = ?", orderId);
        }
        for (Long userId : userIds) {
            jdbc.update("DELETE FROM notification_inbox WHERE recipient_id = ?", userId);
        }
        for (Long organizationId : organizationIds) {
            jdbc.update("DELETE FROM notification_inbox WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM product_variants WHERE product_id IN (SELECT id FROM products WHERE organization_id = ?)", organizationId);
            jdbc.update("DELETE FROM products WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM integration_tokens WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_category_permissions WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organizations WHERE id = ?", organizationId);
        }
        jdbc.update("DELETE FROM categories WHERE id = ?", clothing.getId());
        for (Long userId : userIds) {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    void theFeedGivesTheShopsOrdersOldestChangeFirstAndContinuesFromTheCursor() throws Exception {
        long first = order(shop, "PENDING", 300);
        long second = order(shop, "PENDING", 200);
        long third = order(shop, "PENDING", 100);
        order(otherShop, "PENDING", 150);

        JsonNode page = body(mockMvc.perform(get(CHANGES + "?limit=2").header(HttpHeaders.AUTHORIZATION, "Bearer " + reader))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(first))
                .andExpect(jsonPath("$.items[1].id").value(second))
                .andExpect(jsonPath("$.hasMore").value(true))
                // Everything a seller needs to send the parcel and to match the line to their own product.
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].shipping.name").value("Blerësi Test"))
                .andExpect(jsonPath("$.items[0].shipping.phone").value("0690000000"))
                .andExpect(jsonPath("$.items[0].shipping.address").value("Rruga e Testit 1, Tiranë"))
                .andExpect(jsonPath("$.items[0].paymentMethod").value("CASH_ON_DELIVERY"))
                .andExpect(jsonPath("$.items[0].paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.items[0].totalAmount").value(30.00))
                .andExpect(jsonPath("$.items[0].changedAt").exists())
                .andExpect(jsonPath("$.items[0].lines.length()").value(1))
                .andExpect(jsonPath("$.items[0].lines[0].productId").value(product))
                .andExpect(jsonPath("$.items[0].lines[0].externalId").value("TSHIRT"))
                .andExpect(jsonPath("$.items[0].lines[0].variantId").value(sizeM))
                .andExpect(jsonPath("$.items[0].lines[0].size").value("M"))
                .andExpect(jsonPath("$.items[0].lines[0].quantity").value(2))
                .andExpect(jsonPath("$.items[0].lines[0].unitPrice").value(15.00))
                .andReturn());
        String cursor = page.get("nextCursor").asText();

        JsonNode rest = body(changes(reader, "?cursor=" + cursor)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(third))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andReturn());
        String end = rest.get("nextCursor").asText();

        // Nothing new: an empty page and the same cursor to ask with again.
        changes(reader, "?cursor=" + end)
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.nextCursor").value(end))
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void anOrderComesAgainWhenItsStatusOrItsPaymentChanges() throws Exception {
        long first = order(shop, "PENDING", 300);
        long second = order(shop, "PENDING", 200);
        String cursor = body(changes(reader, "").andExpect(jsonPath("$.items.length()").value(2)).andReturn())
                .get("nextCursor").asText();

        // The payment of the first order succeeds: only the payment row is written.
        jdbc.update("UPDATE payments SET status = 'SUCCESS', paid_at = UTC_TIMESTAMP() WHERE order_id = ?", first);
        assertThat(jdbc.queryForObject("SELECT updated_at > NOW(6) - INTERVAL 5 SECOND FROM payments WHERE order_id = ?",
                Boolean.class, first)).as("the database stamps the change itself").isTrue();
        age("payments", "order_id", first, 60);
        cursor = body(changes(reader, "?cursor=" + cursor)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(first))
                .andExpect(jsonPath("$.items[0].paymentStatus").value("SUCCESS"))
                .andReturn()).get("nextCursor").asText();

        // The second order is confirmed.
        move(writer, second, "{\"status\":\"CONFIRMED\"}").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT updated_at > NOW(6) - INTERVAL 5 SECOND FROM orders WHERE id = ?",
                Boolean.class, second)).isTrue();
        age("orders", "id", second, 30);
        changes(reader, "?cursor=" + cursor)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(second))
                .andExpect(jsonPath("$.items[0].status").value("CONFIRMED"));
    }

    @Test
    void aChangeOfTheLastSecondsIsHeldBackUntilItHasSettled() throws Exception {
        long old = order(shop, "PENDING", 300);
        long fresh = order(shop, "PENDING", 0);

        String cursor = body(changes(reader, "")
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(old))
                .andReturn()).get("nextCursor").asText();
        // Still readable by itself.
        mockMvc.perform(get(ORDERS + "/" + fresh).header(HttpHeaders.AUTHORIZATION, "Bearer " + reader))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(fresh));

        age("orders", "id", fresh, 15);
        age("payments", "order_id", fresh, 15);
        changes(reader, "?cursor=" + cursor)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(fresh));
    }

    @Test
    void sinceStartsTheFeedFromAPointInTime() throws Exception {
        order(shop, "PENDING", 7200);
        long recent = order(shop, "PENDING", 600);
        String since = java.time.Instant.now().minusSeconds(3600).toString();
        changes(reader, "?since=" + since)
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(recent));
    }

    @Test
    void aShopNeverSeesOrChangesAnotherShopsOrders() throws Exception {
        long theirs = order(otherShop, "PENDING", 300);
        changes(reader, "").andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(get(ORDERS + "/" + theirs).header(HttpHeaders.AUTHORIZATION, "Bearer " + reader))
                .andExpect(status().isNotFound());
        move(writer, theirs, "{\"status\":\"CANCELLED\"}").andExpect(status().isNotFound());
        assertThat(statusOf(theirs)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", Integer.class,
                theirs)).isZero();
    }

    @Test
    void readingAndChangingOrdersNeedTheirOwnScopes() throws Exception {
        long id = order(shop, "PENDING", 300);
        String productsOnly = token(owner, shop, "PRODUCTS_WRITE", "STOCK_WRITE");
        String writeOnly = token(owner, shop, "ORDERS_WRITE");

        changes(productsOnly, "").andExpect(status().isForbidden());
        mockMvc.perform(get(ORDERS + "/" + id).header(HttpHeaders.AUTHORIZATION, "Bearer " + productsOnly))
                .andExpect(status().isForbidden());
        changes(writeOnly, "").andExpect(status().isForbidden());
        move(reader, id, "{\"status\":\"CONFIRMED\"}").andExpect(status().isForbidden());
        move(productsOnly, id, "{\"status\":\"CONFIRMED\"}").andExpect(status().isForbidden());
        assertThat(statusOf(id)).isEqualTo("PENDING");
        // An owner's own sign-in is not an integration token here either.
        mockMvc.perform(get(CHANGES).header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateToken(owner.getEmail())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anOrderMovesByTheSameStepsAsForTheShopsStaff() throws Exception {
        long id = order(shop, "PENDING", 300);
        // A person named like the token must not be recorded as the one who made the change.
        long tokenId = jdbc.queryForObject("SELECT id FROM integration_tokens WHERE organization_id = ? "
                + "AND scopes LIKE '%ORDERS_WRITE%'", Long.class, shop.getId());
        saveUser("ADMIN", "integration-token-" + tokenId);

        move(writer, id, "{\"status\":\"CONFIRMED\"}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.order.status").value("CONFIRMED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ? "
                + "AND from_status = 'PENDING' AND to_status = 'CONFIRMED' AND changed_by_user_id IS NULL",
                Integer.class, id)).isEqualTo(1);

        // A step that is not allowed, a wrong expected status, an unknown status: nothing changes.
        move(writer, id, "{\"status\":\"DELIVERED\"}").andExpect(status().isBadRequest());
        move(writer, id, "{\"status\":\"PROCESSING\",\"expectedStatus\":\"PENDING\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.order.status").value("CONFIRMED"));
        move(writer, id, "{\"status\":\"LOST\"}").andExpect(status().isBadRequest());
        move(writer, id, "{}").andExpect(status().isBadRequest());
        assertThat(statusOf(id)).isEqualTo("CONFIRMED");

        // The same status again is not an error and writes no second history row.
        move(writer, id, "{\"status\":\"CONFIRMED\"}").andExpect(status().isOk());
        move(writer, id, "{\"status\":\"PROCESSING\",\"expectedStatus\":\"CONFIRMED\"}").andExpect(status().isOk());
        move(writer, id, "{\"status\":\"SHIPPED\"}").andExpect(status().isOk());
        move(writer, id, "{\"status\":\"CANCELLED\"}").andExpect(status().isBadRequest());
        move(writer, id, "{\"status\":\"DELIVERED\"}")
                .andExpect(status().isOk())
                // Cash on delivery is paid when the parcel is handed over.
                .andExpect(jsonPath("$.order.paymentStatus").value("SUCCESS"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", Integer.class, id))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ? "
                + "AND changed_by_user_id IS NOT NULL", Integer.class, id)).isZero();
    }

    @Test
    void cancellingAnOrderPutsItsStockBack() throws Exception {
        long id = order(shop, "PENDING", 300);
        // The order took two M when it was placed.
        jdbc.update("UPDATE product_variants SET stock = 3 WHERE id = ?", sizeM);
        jdbc.update("UPDATE products SET stock = 5 WHERE id = ?", product);

        move(writer, id, "{\"status\":\"CANCELLED\",\"expectedStatus\":\"PENDING\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.order.status").value("CANCELLED"));
        assertThat(jdbc.queryForObject("SELECT stock FROM product_variants WHERE id = ?", Integer.class, sizeM)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, product)).isEqualTo(7);

        // Cancelled is final: stock is not put back twice.
        move(writer, id, "{\"status\":\"CANCELLED\"}").andExpect(status().isOk());
        move(writer, id, "{\"status\":\"CONFIRMED\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT stock FROM product_variants WHERE id = ?", Integer.class, sizeM)).isEqualTo(5);
    }

    @Test
    void ofManyStatusChangesAtOnceWithTheSameExpectedStatusExactlyOneIsApplied() throws Exception {
        long id = order(shop, "PENDING", 300);
        int callers = 6;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                Callable<Integer> call = () -> {
                    start.await();
                    return move(writer, id, "{\"status\":\"CONFIRMED\",\"expectedStatus\":\"PENDING\"}")
                            .andReturn().getResponse().getStatus();
                };
                results.add(pool.submit(call));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                statuses.add(result.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(statuses).containsOnly(200, 409);
        assertThat(statuses.stream().filter(status -> status == 200).count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", Integer.class, id))
                .isEqualTo(1);
    }

    @Test
    void badFeedRequestsAreRefused() throws Exception {
        changes(reader, "?cursor=abc").andExpect(status().isBadRequest());
        changes(reader, "?cursor=1-2-3").andExpect(status().isBadRequest());
        changes(reader, "?cursor=99999999999999999999-1").andExpect(status().isBadRequest());
        changes(reader, "?limit=0").andExpect(status().isBadRequest());
        changes(reader, "?limit=101").andExpect(status().isBadRequest());
        changes(reader, "?since=yesterday").andExpect(status().isBadRequest());
        mockMvc.perform(get(ORDERS + "/999999999").header(HttpHeaders.AUTHORIZATION, "Bearer " + reader))
                .andExpect(status().isNotFound());
    }

    // ----------------------------------------------------------------- helpers

    /** An order of two M placed {@code secondsAgo} ago, paid on delivery. */
    private long order(Organization organization, String status, int secondsAgo) {
        jdbc.update("INSERT INTO orders(user_id, organization_id, organization_name, shipping_name, shipping_phone, "
                        + "shipping_address, subtotal_amount, total_amount, status) VALUES(?,?,?,?,?,?,30.00,30.00,?)",
                buyer.getId(), organization.getId(), organization.getName(), "Blerësi Test", "0690000000",
                "Rruga e Testit 1, Tiranë", status);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM orders WHERE organization_id = ?", Long.class,
                organization.getId());
        orderIds.add(id);
        jdbc.update("INSERT INTO order_items(order_id, product_id, variant_id, product_name, variant_info, unit_price, "
                + "quantity, subtotal) VALUES(?,?,?,'Bluzë','M',15.00,2,30.00)", id, product, sizeM);
        jdbc.update("INSERT INTO payments(order_id, method, status) VALUES(?, 'CASH_ON_DELIVERY', 'PENDING')", id);
        age("orders", "id", id, secondsAgo);
        age("payments", "order_id", id, secondsAgo);
        return id;
    }

    /** Sets a row's change time to the past, as if the change had been made then. */
    private void age(String table, String column, long id, int secondsAgo) {
        jdbc.update("UPDATE " + table + " SET updated_at = NOW(6) - INTERVAL ? SECOND WHERE " + column + " = ?",
                secondsAgo, id);
    }

    private String statusOf(long orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private ResultActions changes(String rawToken, String query) throws Exception {
        return mockMvc.perform(get(CHANGES + query).header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken));
    }

    private ResultActions move(String rawToken, long orderId, String body) throws Exception {
        return mockMvc.perform(patch(ORDERS + "/" + orderId + "/status")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String token(User user, Organization organization, String... scopes) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/organizations/" + organization.getId() + "/integration-tokens")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateToken(user.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Test\",\"scopes\":[\"" + String.join("\",\"", scopes) + "\"]}"))
                .andExpect(status().isCreated()).andReturn();
        return body(created).get("token").asText();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void member(Organization organization, User user) {
        jdbc.update("INSERT INTO organization_members(organization_id, user_id, membership_role, status) VALUES(?,?,'OWNER','ACTIVE')",
                organization.getId(), user.getId());
    }

    private Organization saveShop() {
        String id = UUID.randomUUID().toString();
        Organization saved = organizationRepository.saveAndFlush(Organization.builder()
                .name("Order shop " + id).slug("order-shop-" + id).status(OrganizationStatus.ACTIVE).build());
        organizationIds.add(saved.getId());
        return saved;
    }

    private User saveUser(String roleName, String username) {
        Role role = roleRepository.findByName(roleName)
                .orElseGet(() -> roleRepository.saveAndFlush(Role.builder().name(roleName).build()));
        String id = "ord" + UUID.randomUUID().toString().replace("-", "");
        User saved = userRepository.saveAndFlush(User.builder().firstName("Order").lastName("Tester")
                .username(username == null ? id : username).email(id + "@example.test").passwordHash("unused").role(role)
                .emailVerified(true).build());
        userIds.add(saved.getId());
        return saved;
    }
}
