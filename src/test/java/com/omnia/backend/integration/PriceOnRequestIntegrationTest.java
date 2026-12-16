package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.catalog.PriceOnRequest;
import com.omnia.backend.common.ClientFeatures;
import com.omnia.backend.common.exception.ConflictException;
import com.omnia.backend.dto.request.CreateOrderItemRequest;
import com.omnia.backend.dto.request.CreateOrderRequest;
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
import com.omnia.backend.service.interfaces.OrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "Na shkruani për çmimin" on real MySQL: a product listed without a price
 * ({@code priceOnRequest}). It is stored with price 0.00 and no discount, shown only to clients
 * that send {@code X-Omnia-Features: price-on-request} (and always to the shop's own members and
 * platform admins), and refused by every purchase path with HTTP 409.
 * Not @Transactional: every request commits as in production.
 */
class PriceOnRequestIntegrationTest extends AbstractIntegrationTest {

    private static final String ADMIN = "por-admin@example.com";
    private static final String OWNER = "por-owner@example.com";
    private static final String BUYER = "por-buyer@example.com";

    private static final String FEATURES = "X-Omnia-Features";
    private static final String KNOWS = "cart-reminder, price-on-request";
    private static final String MESSAGE = "Ky produkt shitet vetëm me kërkesë. Shkruaji shitësit për çmimin.";
    private static final String SHOP_PHONE = "+355691234567";

    @Autowired private CategoryRepository categoryRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private OrganizationMemberRepository memberRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private OrderService orderService;
    @Autowired private JdbcTemplate jdbc;

    private Category general;
    private Organization seller;
    private String suffix;
    private final List<Long> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        ensureUser(ADMIN, "por_admin", "ADMIN");
        User owner = ensureUser(OWNER, "por_owner", "USER");
        ensureUser(BUYER, "por_buyer", "USER");
        seller = organizationRepository.save(Organization.builder().name("Antikuari " + suffix)
                .slug("antikuari-" + suffix).status(OrganizationStatus.ACTIVE).phone(SHOP_PHONE)
                .businessEmail("antikuari-" + suffix + "@example.com").build());
        memberRepository.save(OrganizationMember.builder().organization(seller).user(owner)
                .membershipRole(OrganizationMemberRole.OWNER).status(OrganizationMemberStatus.ACTIVE).build());
        general = categoryRepository.save(Category.builder().name("Antika " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.GENERAL).build());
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
        for (Long product : products) {
            jdbc.update("DELETE FROM notification_inbox WHERE target_type = 'PRODUCT' AND target_id = ?", product);
            jdbc.update("DELETE FROM products WHERE id = ?", product);
        }
        jdbc.update("DELETE FROM admin_action_log WHERE actor_id = ?", userId(ADMIN));
        jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", seller.getId());
        organizationRepository.deleteById(seller.getId());
        jdbc.update("DELETE FROM categories WHERE id = ?", general.getId());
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

    private long onRequest(String name) throws Exception {
        return create(name, "\"priceOnRequest\":true");
    }

    private long priced(String name, String price) throws Exception {
        return create(name, "\"price\":" + price);
    }

    private BigDecimal storedPrice(long product) {
        return jdbc.queryForObject("SELECT price FROM products WHERE id = ?", BigDecimal.class, product);
    }

    private BigDecimal storedDiscount(long product) {
        return jdbc.queryForObject("SELECT discount_price FROM products WHERE id = ?", BigDecimal.class, product);
    }

    private boolean storedFlag(long product) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT price_on_request FROM products WHERE id = ?", Boolean.class, product));
    }

    private static String checkout(String items) {
        return "{\"shippingName\":\"Ana\",\"shippingEmail\":\"ana@example.com\",\"shippingPhone\":\"+355690000000\","
                + "\"shippingAddress\":\"Rruga e Kavajës, Tiranë\",\"items\":[" + items + "]}";
    }

    private MockHttpServletRequestBuilder listOfCategory() {
        return get("/api/products").param("categoryId", general.getId().toString()).param("sortBy", "id");
    }

    private List<Long> ids(ResultActions result) throws Exception {
        List<Long> ids = new ArrayList<>();
        body(result.andExpect(status().isOk())).get("content").forEach(node -> ids.add(node.get("id").asLong()));
        return ids;
    }

    // ------------------------------------------------------------------ write

    @Test
    void createStoresNoPriceWhateverIsSentAndTheAnswerCarriesTheFlag() throws Exception {
        // A price and a discount sent with the flag are ignored.
        JsonNode created = body(json(ADMIN, post("/api/products"),
                productJson("Orë antike " + suffix, "\"priceOnRequest\":true,\"price\":999.99,\"discountPrice\":5.00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceOnRequest").value(true))
                .andExpect(jsonPath("$.price").value(0.0))
                .andExpect(jsonPath("$.discountPrice").doesNotExist())
                .andExpect(jsonPath("$.purchasable").value(false))
                .andExpect(jsonPath("$.stock").value(5))
                .andExpect(jsonPath("$.status").value("ACTIVE")));
        long clock = created.get("id").asLong();
        products.add(clock);
        assertTrue(created.get("discountPrice").isNull());
        assertEquals(new BigDecimal("0.00"), storedPrice(clock));
        assertNull(storedDiscount(clock));
        assertTrue(storedFlag(clock));

        // No price at all, a zero or a negative one: accepted with the flag.
        for (String fields : List.of("\"priceOnRequest\":true", "\"priceOnRequest\":true,\"price\":0",
                "\"priceOnRequest\":true,\"price\":-3,\"discountPrice\":-1")) {
            long other = create("Pikturë " + suffix, fields);
            assertEquals(new BigDecimal("0.00"), storedPrice(other));
            assertNull(storedDiscount(other));
            assertTrue(storedFlag(other));
        }
    }

    @Test
    void anOrdinaryProductStillNeedsAPriceAboveZero() throws Exception {
        // Absent and false are the same: today's validation, with today's messages on the field "price".
        for (String flag : List.of("", "\"priceOnRequest\":false", "\"priceOnRequest\":null")) {
            json(ADMIN, post("/api/products"), productJson("Vazo " + suffix, flag))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Validation failed"))
                    .andExpect(jsonPath("$.fieldErrors.price[0]").value("must not be null"))
                    .andExpect(jsonPath("$.fieldErrors.price.length()").value(1));
            for (String price : List.of("0", "-1")) {
                json(ADMIN, post("/api/products"),
                        productJson("Vazo " + suffix, "\"price\":" + price + (flag.isEmpty() ? "" : "," + flag)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.fieldErrors.price[0]").value("must be greater than 0"))
                        .andExpect(jsonPath("$.fieldErrors.price.length()").value(1));
            }
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE category_id = ?",
                Integer.class, general.getId()));

        long vase = body(json(ADMIN, post("/api/products"),
                productJson("Vazo " + suffix, "\"price\":20.00,\"discountPrice\":15.00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceOnRequest").value(false))
                .andExpect(jsonPath("$.price").value(20.0))
                .andExpect(jsonPath("$.discountPrice").value(15.0))
                .andExpect(jsonPath("$.purchasable").value(true))).get("id").asLong();
        products.add(vase);
        assertEquals(new BigDecimal("20.00"), storedPrice(vase));
        assertEquals(new BigDecimal("15.00"), storedDiscount(vase));
        assertFalse(storedFlag(vase));
    }

    @Test
    void updateTurnsThePriceOffAndOnAgain() throws Exception {
        long vase = create("Vazo " + suffix, "\"price\":20.00,\"discountPrice\":15.00");

        // On: price and discount are dropped, whatever is sent.
        json(ADMIN, put("/api/products/{id}", vase),
                productJson("Vazo " + suffix, "\"priceOnRequest\":true,\"price\":20.00,\"discountPrice\":15.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceOnRequest").value(true))
                .andExpect(jsonPath("$.price").value(0.0))
                .andExpect(jsonPath("$.discountPrice").doesNotExist())
                .andExpect(jsonPath("$.purchasable").value(false));
        assertEquals(new BigDecimal("0.00"), storedPrice(vase));
        assertNull(storedDiscount(vase));
        assertTrue(storedFlag(vase));

        // An update that does not send the flag is an ordinary one: it needs a price.
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.price[0]").value("must not be null"));
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"price\":0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.price[0]").value("must be greater than 0"));
        assertTrue(storedFlag(vase));

        // Off: a priced product again.
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"price\":30.00,\"discountPrice\":25.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceOnRequest").value(false))
                .andExpect(jsonPath("$.price").value(30.0))
                .andExpect(jsonPath("$.discountPrice").value(25.0))
                .andExpect(jsonPath("$.purchasable").value(true));
        assertEquals(new BigDecimal("30.00"), storedPrice(vase));
        assertEquals(new BigDecimal("25.00"), storedDiscount(vase));
        assertFalse(storedFlag(vase));
    }

    @Test
    void takingThePriceOffIsNotAPriceDropForThoseWhoSavedTheProduct() throws Exception {
        long vase = priced("Vazo " + suffix, "20.00");
        as(BUYER, post("/api/favorites/{id}", vase)).andExpect(status().isCreated());

        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"priceOnRequest\":true"))
                .andExpect(status().isOk());
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"price\":50.00"))
                .andExpect(status().isOk());
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"priceOnRequest\":true"))
                .andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox WHERE recipient_id = ? "
                + "AND kind = 'PRICE_DROP'", Integer.class, userId(BUYER)));

        // A real drop of a priced product is still announced.
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"price\":50.00"))
                .andExpect(status().isOk());
        json(ADMIN, put("/api/products/{id}", vase), productJson("Vazo " + suffix, "\"price\":40.00"))
                .andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox WHERE recipient_id = ? "
                + "AND kind = 'PRICE_DROP' AND target_id = ?", Integer.class, userId(BUYER), vase));
    }

    // ------------------------------------------------------------------ read

    @Test
    void clientsThatDoNotNameTheFeatureDoNotGetTheProduct() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");
        jdbc.update("INSERT INTO product_images (product_id, image_url, is_primary, sort_order) VALUES (?, ?, 1, 1)",
                clock, "https://img.example/ore.jpg");

        // No header, an empty one, other features, a near miss: the released app's view. Signed in or not.
        for (String features : new String[]{null, "", "cart-reminder", "price-on-request-2, price on request, price"}) {
            for (String who : new String[]{null, BUYER}) {
                // By id: as if it did not exist.
                perform(who, features, get("/api/products/{id}", clock))
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.message").value("Product not found"));
                perform(who, features, get("/api/product-images/product/{id}", clock))
                        .andExpect(status().isNotFound());
                // The list of the category (what "similar products" asks for) and of the shop.
                assertEquals(List.of(vase), ids(perform(who, features, listOfCategory())));
                assertEquals(List.of(vase), ids(perform(who, features, get("/api/products")
                        .param("organizationId", seller.getId().toString()).param("sortBy", "id"))));
                // Search by keyword.
                assertEquals(List.of(vase), ids(perform(who, features, get("/api/products")
                        .param("keyword", "antike " + suffix).param("sortBy", "id"))));
                perform(who, features, listOfCategory())
                        .andExpect(jsonPath("$.totalElements").value(1));
                // The ordinary product is there as always.
                perform(who, features, get("/api/products/{id}", vase))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.priceOnRequest").value(false))
                        .andExpect(jsonPath("$.price").value(20.0));
            }
        }
    }

    @Test
    void clientsThatNameTheFeatureGetItEverywhere() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");
        jdbc.update("INSERT INTO product_images (product_id, image_url, is_primary, sort_order) VALUES (?, ?, 1, 1)",
                clock, "https://img.example/ore.jpg");

        for (String features : List.of("price-on-request", KNOWS, " X ,  PRICE-On-Request ")) {
            for (String who : new String[]{null, BUYER}) {
                perform(who, features, get("/api/products/{id}", clock))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.id").value(clock))
                        .andExpect(jsonPath("$.priceOnRequest").value(true))
                        .andExpect(jsonPath("$.price").value(0.0))
                        .andExpect(jsonPath("$.discountPrice").doesNotExist())
                        .andExpect(jsonPath("$.purchasable").value(false))
                        .andExpect(jsonPath("$.imageUrls[0]").value("https://img.example/ore.jpg"));
                perform(who, features, get("/api/product-images/product/{id}", clock))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(1));
                assertEquals(List.of(clock, vase), ids(perform(who, features, listOfCategory())));
                assertEquals(List.of(clock, vase), ids(perform(who, features, get("/api/products")
                        .param("organizationId", seller.getId().toString()).param("sortBy", "id"))));
                assertEquals(List.of(clock, vase), ids(perform(who, features, get("/api/products")
                        .param("keyword", "antike " + suffix).param("sortBy", "id"))));
                perform(who, features, listOfCategory())
                        .andExpect(jsonPath("$.content[0].priceOnRequest").value(true))
                        .andExpect(jsonPath("$.content[0].price").value(0.0))
                        .andExpect(jsonPath("$.content[1].priceOnRequest").value(false))
                        .andExpect(jsonPath("$.content[1].price").value(20.0));
            }
        }
    }

    @Test
    void theShopAndPlatformAdminsAlwaysGetItWithoutTheHeader() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");

        // The seller panel: the shop's own list and the product by id.
        assertEquals(List.of(clock, vase), ids(as(OWNER, get("/api/products")
                .param("organizationId", seller.getId().toString()).param("sortBy", "id"))));
        as(OWNER, get("/api/products/{id}", clock))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceOnRequest").value(true));
        as(OWNER, get("/api/product-images/product/{id}", clock)).andExpect(status().isOk());

        // Platform admins: every list and by id.
        assertEquals(List.of(clock, vase), ids(as(ADMIN, listOfCategory())));
        assertEquals(List.of(clock, vase), ids(as(ADMIN, get("/api/products")
                .param("organizationId", seller.getId().toString()).param("sortBy", "id"))));
        as(ADMIN, get("/api/products/{id}", clock))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceOnRequest").value(true));

        // The owner is an ordinary visitor in the public catalogue (no organizationId): the header decides.
        assertEquals(List.of(vase), ids(as(OWNER, listOfCategory())));
    }

    @Test
    void theShopPhoneIsGivenForAProductWithoutAPriceOnly() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");

        // Price on request: the phone, so the buyer can write to the shop; the e-mail stays as it was.
        mockMvc.perform(get("/api/products/{id}", clock).header(FEATURES, KNOWS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerPhone").value(SHOP_PHONE))
                .andExpect(jsonPath("$.sellerEmail").doesNotExist())
                .andExpect(jsonPath("$.contactEnabled").value(false));
        mockMvc.perform(listOfCategory().header(FEATURES, KNOWS))
                .andExpect(jsonPath("$.content[0].id").value(clock))
                .andExpect(jsonPath("$.content[0].sellerPhone").value(SHOP_PHONE))
                .andExpect(jsonPath("$.content[1].sellerPhone").doesNotExist());

        // An ordinary priced product: no phone, as before.
        JsonNode ordinary = body(mockMvc.perform(get("/api/products/{id}", vase).header(FEATURES, KNOWS))
                .andExpect(status().isOk()));
        assertTrue(ordinary.get("sellerPhone").isNull());
        assertTrue(ordinary.get("sellerEmail").isNull());

        // A shop without a phone: null, nothing else changes.
        jdbc.update("UPDATE organizations SET phone = NULL WHERE id = ?", seller.getId());
        JsonNode noPhone = body(mockMvc.perform(get("/api/products/{id}", clock).header(FEATURES, KNOWS))
                .andExpect(status().isOk()));
        assertTrue(noPhone.get("sellerPhone").isNull());
    }

    @Test
    void aSavedProductFollowsTheSameRule() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");

        // A client that cannot show it cannot save it either.
        as(BUYER, post("/api/favorites/{id}", clock)).andExpect(status().isNotFound());
        as(BUYER, post("/api/favorites/{id}", clock).header(FEATURES, KNOWS)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceOnRequest").value(true))
                .andExpect(jsonPath("$.price").value(0.0));
        as(BUYER, post("/api/favorites/{id}", vase)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceOnRequest").value(false));

        as(BUYER, get("/api/favorites"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].productId").value(vase))
                .andExpect(jsonPath("$[0].priceOnRequest").value(false))
                .andExpect(jsonPath("$[0].price").value(20.0));
        as(BUYER, get("/api/favorites").header(FEATURES, KNOWS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.productId == " + clock + ")].priceOnRequest").value(true))
                .andExpect(jsonPath("$[?(@.productId == " + vase + ")].priceOnRequest").value(false));
    }

    // ------------------------------------------------------------------ buying

    @Test
    void everyPurchasePathRefusesItWithOrWithoutTheHeader() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");

        for (String features : new String[]{null, KNOWS}) {
            // Add to cart.
            perform(BUYER, features, post("/api/cart").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"productId\":" + clock + ",\"quantity\":1}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(MESSAGE));
            // Checkout, alone and next to an ordinary product: nothing is ordered.
            perform(BUYER, features, post("/api/orders/checkout").contentType(MediaType.APPLICATION_JSON)
                    .content(checkout("{\"productId\":" + clock + ",\"quantity\":1}")))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(MESSAGE));
            perform(BUYER, features, post("/api/orders/checkout").contentType(MediaType.APPLICATION_JSON)
                    .content(checkout("{\"productId\":" + vase + ",\"quantity\":1},"
                            + "{\"productId\":" + clock + ",\"quantity\":1}")))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(MESSAGE));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM cart_items WHERE product_id = ?", Integer.class, clock));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = ?", Integer.class, userId(BUYER)));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM order_items WHERE product_id IN (?, ?)",
                Integer.class, clock, vase));
        assertEquals(5, jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, clock));
        assertEquals(5, jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, vase));

        // The ordinary product is bought as always.
        json(BUYER, post("/api/cart"), "{\"productId\":" + vase + ",\"quantity\":1}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));
        json(BUYER, post("/api/orders/checkout"), checkout("{\"productId\":" + vase + ",\"quantity\":1}"))
                .andExpect(status().isCreated());
        assertEquals(4, jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, vase));
    }

    @Test
    void directOrderCreationRefusesItToo() throws Exception {
        long clock = onRequest("Orë antike " + suffix);

        // The retired one-step endpoint answers 410 for every product, as before.
        json(BUYER, post("/api/orders"), checkout("{\"productId\":" + clock + ",\"quantity\":1}"))
                .andExpect(status().isGone());

        // The order service behind it (still used inside the server) has the rule as well: 409.
        CreateOrderItemRequest item = new CreateOrderItemRequest();
        item.setProductId(clock);
        item.setQuantity(1);
        CreateOrderRequest request = CreateOrderRequest.builder().shippingName("Ana")
                .shippingEmail("ana@example.com").shippingPhone("+355690000000")
                .shippingAddress("Rruga e Kavajës, Tiranë").items(List.of(item)).build();
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(BUYER, "n/a", "ROLE_USER"));
        try {
            ConflictException refused = assertThrows(ConflictException.class, () -> orderService.createOrder(request));
            assertEquals(MESSAGE, refused.getMessage());
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = ?", Integer.class, userId(BUYER)));
        assertEquals(5, jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, clock));
    }

    // ------------------------------------------------------------------ filters and sorting

    @Test
    void priceAndOnSaleFiltersNeverMatchIt() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = create("Vazo antike " + suffix, "\"price\":20.00,\"discountPrice\":15.00");
        long lamp = priced("Llambë antike " + suffix, "60.00");

        // Without a filter all three are listed.
        assertEquals(List.of(clock, vase, lamp), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS))));

        // Its stored 0.00 is not a price: no minimum, maximum or range finds it.
        assertEquals(List.of(vase, lamp), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("minPrice", "0"))));
        assertEquals(List.of(vase, lamp), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("maxPrice", "1000"))));
        assertEquals(List.of(vase), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("maxPrice", "30"))));
        assertEquals(List.of(vase, lamp), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("minPrice", "0").param("maxPrice", "1000"))));
        assertEquals(List.of(lamp), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("minPrice", "50"))));

        // On sale: the discounted product only. Free shipping and "pay online" are about buying: not it.
        assertEquals(List.of(vase), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("onSale", "true"))));
        assertEquals(List.of(vase, lamp), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS)
                .param("paymentOnline", "true"))));

        // The same filters for a shop member and an admin, who see it without the header.
        assertEquals(List.of(vase, lamp), ids(as(ADMIN, listOfCategory().param("minPrice", "0"))));
        assertEquals(List.of(vase), ids(as(ADMIN, listOfCategory().param("onSale", "true"))));
        assertEquals(List.of(vase, lamp), ids(as(OWNER, get("/api/products").param("sortBy", "id")
                .param("organizationId", seller.getId().toString()).param("maxPrice", "1000"))));
    }

    @Test
    void sortingByPricePutsItLastInBothDirections() throws Exception {
        long clock = onRequest("Orë antike " + suffix);
        long vase = priced("Vazo antike " + suffix, "20.00");
        long lamp = priced("Llambë antike " + suffix, "60.00");
        long painting = onRequest("Pikturë antike " + suffix);

        MockHttpServletRequestBuilder asc = get("/api/products").param("categoryId", general.getId().toString())
                .param("sortBy", "price").param("sortDir", "asc").header(FEATURES, KNOWS);
        MockHttpServletRequestBuilder desc = get("/api/products").param("categoryId", general.getId().toString())
                .param("sortBy", "price").param("sortDir", "desc").header(FEATURES, KNOWS);
        List<Long> ascending = ids(mockMvc.perform(asc));
        List<Long> descending = ids(mockMvc.perform(desc));
        assertEquals(List.of(vase, lamp), ascending.subList(0, 2));
        assertEquals(List.of(lamp, vase), descending.subList(0, 2));
        assertEquals(java.util.Set.of(clock, painting), new java.util.HashSet<>(ascending.subList(2, 4)));
        assertEquals(java.util.Set.of(clock, painting), new java.util.HashSet<>(descending.subList(2, 4)));

        // Other sorts are not touched: by id it stands where its id puts it.
        assertEquals(List.of(clock, vase, lamp, painting), ids(mockMvc.perform(listOfCategory().header(FEATURES, KNOWS))));
        assertEquals(List.of(painting, lamp, vase, clock), ids(mockMvc.perform(listOfCategory()
                .param("sortDir", "desc").header(FEATURES, KNOWS))));

        // Without the header the price sort is the old one over the ordinary products.
        assertEquals(List.of(vase, lamp), ids(mockMvc.perform(get("/api/products")
                .param("categoryId", general.getId().toString()).param("sortBy", "price").param("sortDir", "asc"))));
        assertEquals(List.of(lamp, vase), ids(mockMvc.perform(get("/api/products")
                .param("categoryId", general.getId().toString()).param("sortBy", "price").param("sortDir", "desc"))));
    }

    // ------------------------------------------------------------------ the header

    @Test
    void theFeatureHeaderIsACommaSeparatedCaseInsensitiveList() {
        assertEquals("price-on-request", PriceOnRequest.FEATURE);
        assertEquals("X-Omnia-Features", ClientFeatures.HEADER);
        assertTrue(ClientFeatures.has("price-on-request", PriceOnRequest.FEATURE));
        assertTrue(ClientFeatures.has("cart-reminder,  Price-On-Request ,b", PriceOnRequest.FEATURE));
        assertFalse(ClientFeatures.has(null, PriceOnRequest.FEATURE));
        assertFalse(ClientFeatures.has("", PriceOnRequest.FEATURE));
        assertFalse(ClientFeatures.has("price-on-request-2,price", PriceOnRequest.FEATURE));
        assertFalse(ClientFeatures.has("price on request", PriceOnRequest.FEATURE));
        // Outside a request (jobs): no client, no feature.
        assertFalse(PriceOnRequest.clientKnows());
    }

    private ResultActions perform(String who, String features, MockHttpServletRequestBuilder request) throws Exception {
        if (features != null) {
            request = request.header(FEATURES, features);
        }
        return who == null ? mockMvc.perform(request) : as(who, request);
    }
}
