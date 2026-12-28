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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Products through the integration API: created the first time an external id is sent and updated
 * every time after, always in the token's own shop, under the shop's category permissions, and
 * without an update ever overwriting stock that Omnia has sold from.
 */
class IntegrationProductIntegrationTest extends AbstractIntegrationTest {

    private static final String PRODUCTS = "/api/integrations/v1/products";
    private static final String DESCRIPTION = "Një përshkrim i mjaftueshëm për produktin e testit.";

    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> organizationIds = new ArrayList<>();
    private final List<Long> categoryIds = new ArrayList<>();

    private User owner;
    private User otherOwner;
    private Organization shop;
    private Organization otherShop;
    private Category general;
    private Category clothing;
    private Category notGranted;
    private Category createOnly;
    private String token;
    private String otherToken;

    @BeforeEach
    void setUp() throws Exception {
        owner = saveUser("USER", null);
        otherOwner = saveUser("USER", null);
        shop = saveShop();
        otherShop = saveShop();
        member(shop, owner);
        member(otherShop, otherOwner);
        general = saveCategory(CategoryKind.GENERAL);
        clothing = saveCategory(CategoryKind.CLOTHING);
        notGranted = saveCategory(CategoryKind.GENERAL);
        createOnly = saveCategory(CategoryKind.GENERAL);
        grant(shop, general, true, true);
        grant(shop, clothing, true, true);
        grant(shop, createOnly, true, false);
        grant(otherShop, general, true, true);
        token = token(owner, shop, "PRODUCTS_WRITE");
        otherToken = token(otherOwner, otherShop, "PRODUCTS_WRITE");
    }

    @AfterEach
    void cleanUp() {
        for (Long organizationId : organizationIds) {
            jdbc.update("DELETE FROM notification_inbox WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM product_variants WHERE product_id IN (SELECT id FROM products WHERE organization_id = ?)", organizationId);
            jdbc.update("DELETE FROM products WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM integration_tokens WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_category_permissions WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organizations WHERE id = ?", organizationId);
        }
        for (Long categoryId : categoryIds) {
            jdbc.update("DELETE FROM categories WHERE id = ?", categoryId);
        }
        for (Long userId : userIds) {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    void theFirstRequestCreatesTheProductAndLaterOnesUpdateIt() throws Exception {
        JsonNode created = body(upsert(token, "SKU-1", product("Çanta", "20.00", 7, general))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.externalId").value("SKU-1"))
                .andExpect(jsonPath("$.name").value("Çanta"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.stock").value(7))
                .andExpect(jsonPath("$.updatedAt").exists())
                .andReturn());
        long id = created.get("id").asLong();
        assertThat(created.get("price").decimalValue()).isEqualByComparingTo("20.00");

        JsonNode updated = body(upsert(token, "SKU-1", product("Çanta e re", "18.50", 7, general))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.name").value("Çanta e re"))
                .andReturn());
        assertThat(updated.get("price").decimalValue()).isEqualByComparingTo("18.50");

        // The same request again changes nothing and makes no second product.
        upsert(token, "SKU-1", product("Çanta e re", "18.50", 7, general))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        assertThat(productsOf(shop)).isEqualTo(1);

        mockMvc.perform(get(PRODUCTS + "/SKU-1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.name").value("Çanta e re"));
        mockMvc.perform(get(PRODUCTS + "/SKU-2").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound());

        // The product belongs to the shop and to no person.
        assertThat(jdbc.queryForObject("SELECT organization_id FROM products WHERE id = ?", Long.class, id))
                .isEqualTo(shop.getId());
        assertThat(jdbc.queryForObject("SELECT created_by FROM products WHERE id = ?", Long.class, id)).isNull();
    }

    @Test
    void anUpdateNeverOverwritesStockThatOmniaSoldFrom() throws Exception {
        long id = body(upsert(token, "SKU-1", product("Çanta", "20.00", 7, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        // Two were sold on Omnia; the outside system does not know yet and still sends 7.
        jdbc.update("UPDATE products SET stock = 5 WHERE id = ?", id);

        upsert(token, "SKU-1", product("Çanta", "19.00", 7, general))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stock").value(5));
        upsert(token, "SKU-1", product("Çanta", "19.00", 0, general))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stock").value(5));
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isEqualTo(5);
    }

    @Test
    void sizesKeepTheirStoredStockAndOnlyANewSizeTakesTheStockThatWasSent() throws Exception {
        String sizes = ",\"sizes\":[{\"value\":\"M\",\"stock\":3},{\"value\":\"L\",\"stock\":2}]";
        long id = body(upsert(token, "TSHIRT", sized("Bluzë", clothing, sizes))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stock").value(5))
                .andExpect(jsonPath("$.sizes.length()").value(2))
                .andReturn()).get("id").asLong();
        // Two M were sold on Omnia.
        jdbc.update("UPDATE product_variants SET stock = 1 WHERE product_id = ? AND variant_value = 'M'", id);
        jdbc.update("UPDATE products SET stock = 3 WHERE id = ?", id);

        String more = ",\"sizes\":[{\"value\":\"m\",\"stock\":3},{\"value\":\"L\",\"stock\":9},{\"value\":\"XL\",\"stock\":4}]";
        upsert(token, "TSHIRT", sized("Bluzë", clothing, more))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sizes.length()").value(3))
                .andExpect(jsonPath("$.stock").value(7));
        assertThat(sizeStock(id, "M")).isEqualTo(1);
        assertThat(sizeStock(id, "L")).isEqualTo(2);
        assertThat(sizeStock(id, "XL")).isEqualTo(4);

        // Without "sizes" the sizes stay exactly as they are.
        upsert(token, "TSHIRT", sized("Bluzë e re", clothing, ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Bluzë e re"))
                .andExpect(jsonPath("$.sizes.length()").value(3))
                .andExpect(jsonPath("$.stock").value(7));
    }

    @Test
    void theShopIsAlwaysTheTokensWhateverTheBodySays() throws Exception {
        String body = "{\"name\":\"Çanta\",\"description\":\"" + DESCRIPTION + "\",\"price\":20.00,\"stock\":3,"
                + "\"categoryId\":" + general.getId() + ",\"organizationId\":" + otherShop.getId() + "}";
        upsert(token, "SKU-1", body).andExpect(status().isCreated());
        assertThat(productsOf(shop)).isEqualTo(1);
        assertThat(productsOf(otherShop)).isZero();
    }

    @Test
    void twoShopsCanUseTheSameExternalIdAndNeverSeeEachOthersProducts() throws Exception {
        long mine = body(upsert(token, "SKU-1", product("Imja", "20.00", 3, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        mockMvc.perform(get(PRODUCTS + "/SKU-1").header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(PRODUCTS).header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));

        long theirs = body(upsert(otherToken, "SKU-1", product("E tyre", "9.00", 1, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        assertThat(theirs).isNotEqualTo(mine);
        mockMvc.perform(get(PRODUCTS + "/SKU-1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.name").value("Imja"));
        // The other shop cannot take the product over by its Omnia id either.
        link(otherToken, mine, "THEIRS").andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT external_id FROM products WHERE id = ?", String.class, mine))
                .isEqualTo("SKU-1");
    }

    @Test
    void theShopsCategoryPermissionsStillDecide() throws Exception {
        upsert(token, "NO-1", product("Jo", "5.00", 1, notGranted)).andExpect(status().isForbidden());
        assertThat(productsOf(shop)).isZero();

        upsert(token, "ONCE-1", product("Një herë", "5.00", 1, createOnly)).andExpect(status().isCreated());
        upsert(token, "ONCE-1", product("Ndryshuar", "6.00", 1, createOnly)).andExpect(status().isForbidden());
        // Moving a product into a category the shop may not create in is refused too.
        upsert(token, "MOVE-1", product("Lëviz", "5.00", 1, general)).andExpect(status().isCreated());
        upsert(token, "MOVE-1", product("Lëviz", "5.00", 1, notGranted)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT name FROM products WHERE organization_id = ? AND external_id = 'ONCE-1'",
                String.class, shop.getId())).isEqualTo("Një herë");
    }

    @Test
    void aTokenWithoutTheProductScopeCannotReadOrWriteProducts() throws Exception {
        upsert(token, "SKU-1", product("Çanta", "20.00", 3, general)).andExpect(status().isCreated());
        String ordersOnly = token(owner, shop, "ORDERS_READ", "ORDERS_WRITE");
        upsert(ordersOnly, "SKU-2", product("Jo", "5.00", 1, general)).andExpect(status().isForbidden());
        upsert(ordersOnly, "SKU-1", product("Jo", "5.00", 1, general)).andExpect(status().isForbidden());
        mockMvc.perform(get(PRODUCTS + "/SKU-1").header(HttpHeaders.AUTHORIZATION, "Bearer " + ordersOnly))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(PRODUCTS).header(HttpHeaders.AUTHORIZATION, "Bearer " + ordersOnly))
                .andExpect(status().isForbidden());
        link(ordersOnly, 1, "X-1").andExpect(status().isForbidden());
        assertThat(productsOf(shop)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT name FROM products WHERE organization_id = ?", String.class,
                shop.getId())).isEqualTo("Çanta");
    }

    @Test
    void aUserNamedLikeATokenIsNeverTakenForTheCaller() throws Exception {
        // A platform administrator may create in any category. If the token's name were looked up
        // as a username, this account would lend the token that power.
        long tokenId = jdbc.queryForObject(
                "SELECT MAX(id) FROM integration_tokens WHERE organization_id = ?", Long.class, shop.getId());
        saveUser("ADMIN", "integration-token-" + tokenId);

        upsert(token, "NO-1", product("Jo", "5.00", 1, notGranted)).andExpect(status().isForbidden());
        long id = body(upsert(token, "SKU-1", product("Çanta", "20.00", 3, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        assertThat(jdbc.queryForObject("SELECT created_by FROM products WHERE id = ?", Long.class, id)).isNull();
    }

    @Test
    void badRequestsAreRefusedAndCreateNothing() throws Exception {
        upsert(token, "-starts-wrong", product("Jo", "5.00", 1, general)).andExpect(status().isBadRequest());
        upsert(token, "a".repeat(101), product("Jo", "5.00", 1, general)).andExpect(status().isBadRequest());
        upsert(token, "has,comma", product("Jo", "5.00", 1, general)).andExpect(status().isBadRequest());
        // The app's own product rules apply: a name, a price, a category that exists.
        upsert(token, "SKU-1", "{\"description\":\"" + DESCRIPTION + "\",\"price\":5.00,\"stock\":1,\"categoryId\":"
                + general.getId() + "}").andExpect(status().isBadRequest());
        upsert(token, "SKU-1", "{\"name\":\"Pa çmim\",\"description\":\"" + DESCRIPTION + "\",\"stock\":1,\"categoryId\":"
                + general.getId() + "}").andExpect(status().isBadRequest());
        upsert(token, "SKU-1", "{\"name\":\"Pa kategori\",\"price\":5.00,\"stock\":1}").andExpect(status().isBadRequest());
        upsert(token, "SKU-1", "{\"name\":\"Kategori e panjohur\",\"description\":\"" + DESCRIPTION
                + "\",\"price\":5.00,\"stock\":1,\"categoryId\":999999999}").andExpect(status().isNotFound());
        mockMvc.perform(get(PRODUCTS + "?size=101").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest());
        assertThat(productsOf(shop)).isZero();
    }

    @Test
    void aProductRemovedInOmniaIsNotBroughtBackByAnUpdate() throws Exception {
        long id = body(upsert(token, "SKU-1", product("Çanta", "20.00", 3, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", id);

        upsert(token, "SKU-1", product("Çanta sërish", "20.00", 3, general)).andExpect(status().isConflict());
        mockMvc.perform(get(PRODUCTS + "/SKU-1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.name").value("Çanta"));
        assertThat(productsOf(shop)).isEqualTo(1);
    }

    @Test
    void anExistingProductOfTheShopCanBeLinkedAndIsThenUpdatedNotCopied() throws Exception {
        // Made by the owner in the app, before the outside system was connected.
        long old = body(mockMvc.perform(post("/api/products")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtService.generateToken(owner.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"E vjetër\",\"description\":\"" + DESCRIPTION + "\",\"price\":30.00,\"stock\":4,"
                                + "\"categoryId\":" + general.getId() + ",\"organizationId\":" + shop.getId() + "}"))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        long other = body(upsert(token, "SKU-1", product("Çanta", "20.00", 3, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();

        mockMvc.perform(get(PRODUCTS + "?linked=false").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(old))
                .andExpect(jsonPath("$.items[0].externalId").doesNotExist());
        mockMvc.perform(get(PRODUCTS + "?linked=true").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(other));
        mockMvc.perform(get(PRODUCTS + "?size=1&page=1").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(other));

        link(token, old, "SKU-1").andExpect(status().isConflict());
        link(token, old, "OLD-1").andExpect(status().isOk()).andExpect(jsonPath("$.externalId").value("OLD-1"));
        link(token, old, "OLD-1").andExpect(status().isOk());
        link(token, old, "OLD-2").andExpect(status().isConflict());
        link(token, 999999999L, "OLD-3").andExpect(status().isNotFound());

        upsert(token, "OLD-1", product("E vjetër, e përditësuar", "29.00", 99, general))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(old))
                .andExpect(jsonPath("$.stock").value(4));
        assertThat(productsOf(shop)).isEqualTo(2);
    }

    @Test
    void twoRequestsAtOnceForTheSameNewExternalIdMakeOneProduct() throws Exception {
        int callers = 6;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                String name = "Çanta " + i;
                Callable<Integer> call = () -> {
                    start.await();
                    return upsert(token, "RACE-1", product(name, "20.00", 3, general)).andReturn().getResponse().getStatus();
                };
                results.add(pool.submit(call));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get(60, TimeUnit.SECONDS));
            }
            assertThat(statuses).containsOnly(200, 201);
            assertThat(statuses.stream().filter(status -> status == 201).count()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(productsOf(shop)).isEqualTo(1);
    }

    // ------------------------------------------------------------------- stock

    @Test
    void stockIsSetOnlyWhenTheExpectedValueIsRight() throws Exception {
        long id = body(upsert(token, "SKU-1", product("Çanta", "20.00", 7, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        String stockToken = token(owner, shop, "STOCK_WRITE");

        stock(stockToken, "SKU-1", "{\"stock\":12,\"expectedStock\":7}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.product.stock").value(12));

        // One was sold on Omnia; the caller still believes 12.
        jdbc.update("UPDATE products SET stock = 11 WHERE id = ?", id);
        stock(stockToken, "SKU-1", "{\"stock\":20,\"expectedStock\":12}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.product.stock").value(11));
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isEqualTo(11);

        // Without an expected value nothing is written, unless the caller says so outright.
        stock(stockToken, "SKU-1", "{\"stock\":20}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isEqualTo(11);
        stock(stockToken, "SKU-1", "{\"stock\":20,\"force\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.product.stock").value(20));

        // A stock-only token may read the product it keeps in step.
        mockMvc.perform(get(PRODUCTS + "/SKU-1").header(HttpHeaders.AUTHORIZATION, "Bearer " + stockToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stock").value(20));
    }

    @Test
    void stockOfSizesIsSetTogetherOrNotAtAll() throws Exception {
        String sizes = ",\"sizes\":[{\"value\":\"M\",\"stock\":3},{\"value\":\"L\",\"stock\":2},{\"value\":\"XL\",\"stock\":4}]";
        long id = body(upsert(token, "TSHIRT", sized("Bluzë", clothing, sizes))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        String stockToken = token(owner, shop, "STOCK_WRITE");

        // Only the sizes that are sent change; the product's stock is their sum.
        stock(stockToken, "TSHIRT", "{\"sizes\":[{\"value\":\"m\",\"stock\":10,\"expectedStock\":3}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.product.stock").value(16));
        assertThat(sizeStock(id, "M")).isEqualTo(10);
        assertThat(sizeStock(id, "L")).isEqualTo(2);

        // L is right, XL is wrong: neither is written.
        stock(stockToken, "TSHIRT", "{\"sizes\":[{\"value\":\"L\",\"stock\":0,\"expectedStock\":2},"
                + "{\"value\":\"XL\",\"stock\":0,\"expectedStock\":9}]}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.product.stock").value(16));
        assertThat(sizeStock(id, "L")).isEqualTo(2);
        assertThat(sizeStock(id, "XL")).isEqualTo(4);

        stock(stockToken, "TSHIRT", "{\"stock\":5,\"expectedStock\":16}").andExpect(status().isBadRequest());
        stock(stockToken, "TSHIRT", "{\"sizes\":[]}").andExpect(status().isBadRequest());
        stock(stockToken, "TSHIRT", "{\"sizes\":[{\"value\":\"S\",\"stock\":1,\"expectedStock\":0}]}")
                .andExpect(status().isBadRequest());
        stock(stockToken, "TSHIRT", "{\"sizes\":[{\"value\":\"M\",\"stock\":1,\"expectedStock\":10},"
                + "{\"value\":\"M\",\"stock\":2,\"expectedStock\":10}]}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isEqualTo(16);
    }

    @Test
    void stockRequestsThatAreWrongOrNotAllowedChangeNothing() throws Exception {
        long id = body(upsert(token, "SKU-1", product("Çanta", "20.00", 7, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        String stockToken = token(owner, shop, "STOCK_WRITE");

        // The product token has no stock scope; the other shop's token does not see the product.
        stock(token, "SKU-1", "{\"stock\":1,\"expectedStock\":7}").andExpect(status().isForbidden());
        String otherStock = token(otherOwner, otherShop, "STOCK_WRITE");
        stock(otherStock, "SKU-1", "{\"stock\":1,\"expectedStock\":7}").andExpect(status().isNotFound());
        stock(stockToken, "SKU-9", "{\"stock\":1,\"expectedStock\":7}").andExpect(status().isNotFound());

        stock(stockToken, "SKU-1", "{\"stock\":-1,\"expectedStock\":7}").andExpect(status().isBadRequest());
        stock(stockToken, "SKU-1", "{\"stock\":1000001,\"expectedStock\":7}").andExpect(status().isBadRequest());
        stock(stockToken, "SKU-1", "{\"expectedStock\":7}").andExpect(status().isBadRequest());
        stock(stockToken, "SKU-1", "{\"sizes\":[{\"value\":\"M\",\"stock\":1,\"expectedStock\":7}]}")
                .andExpect(status().isBadRequest());
        // A stock token cannot create or change the product itself.
        upsert(stockToken, "SKU-1", product("Jo", "1.00", 1, general)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, id)).isEqualTo("Çanta");

        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", id);
        stock(stockToken, "SKU-1", "{\"stock\":1,\"expectedStock\":7}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.applied").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isEqualTo(7);
    }

    @Test
    void ofManyStockWritesAtOnceWithTheSameExpectedValueExactlyOneIsApplied() throws Exception {
        long id = body(upsert(token, "SKU-1", product("Çanta", "20.00", 10, general))
                .andExpect(status().isCreated()).andReturn()).get("id").asLong();
        String stockToken = token(owner, shop, "STOCK_WRITE");
        int callers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                int target = 20 + i;
                Callable<Integer> call = () -> {
                    start.await();
                    return stock(stockToken, "SKU-1", "{\"stock\":" + target + ",\"expectedStock\":10}")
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
        assertThat(jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, id)).isBetween(20, 27);
    }

    private ResultActions stock(String rawToken, String externalId, String body) throws Exception {
        return mockMvc.perform(put(PRODUCTS + "/{externalId}/stock", externalId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    // ----------------------------------------------------------------- helpers

    private String product(String name, String price, int stock, Category category) throws Exception {
        return "{\"name\":" + objectMapper.writeValueAsString(name) + ",\"description\":\"" + DESCRIPTION
                + "\",\"price\":" + price + ",\"stock\":" + stock + ",\"categoryId\":" + category.getId() + "}";
    }

    private String sized(String name, Category category, String sizes) throws Exception {
        return "{\"name\":" + objectMapper.writeValueAsString(name) + ",\"description\":\"" + DESCRIPTION
                + "\",\"price\":15.00,\"categoryId\":" + category.getId() + sizes + "}";
    }

    private ResultActions upsert(String rawToken, String externalId, String body) throws Exception {
        return mockMvc.perform(put(PRODUCTS + "/{externalId}", externalId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions link(String rawToken, long productId, String externalId) throws Exception {
        return mockMvc.perform(put("/api/integrations/v1/product-links/{id}", productId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalId\":\"" + externalId + "\"}"));
    }

    private int productsOf(Organization organization) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE organization_id = ?", Integer.class,
                organization.getId());
    }

    private int sizeStock(long productId, String size) {
        return jdbc.queryForObject("SELECT stock FROM product_variants WHERE product_id = ? AND variant_value = ?",
                Integer.class, productId, size);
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

    private void grant(Organization organization, Category category, boolean create, boolean update) {
        jdbc.update("INSERT INTO organization_category_permissions(organization_id, category_id, can_create, can_update, "
                + "can_delete, status) VALUES(?,?,?,?,FALSE,'ACTIVE')", organization.getId(), category.getId(), create, update);
    }

    private Category saveCategory(CategoryKind kind) {
        Category saved = categoryRepository.saveAndFlush(Category.builder().name("Integration " + UUID.randomUUID())
                .description("Category used by integration product tests").status(CategoryStatus.ACTIVE).kind(kind).build());
        categoryIds.add(saved.getId());
        return saved;
    }

    private Organization saveShop() {
        String id = UUID.randomUUID().toString();
        Organization saved = organizationRepository.saveAndFlush(Organization.builder()
                .name("Product shop " + id).slug("product-shop-" + id).status(OrganizationStatus.ACTIVE).build());
        organizationIds.add(saved.getId());
        return saved;
    }

    private User saveUser(String roleName, String username) {
        Role role = roleRepository.findByName(roleName)
                .orElseGet(() -> roleRepository.saveAndFlush(Role.builder().name(roleName).build()));
        String id = "prd" + UUID.randomUUID().toString().replace("-", "");
        User saved = userRepository.saveAndFlush(User.builder().firstName("Product").lastName("Tester")
                .username(username == null ? id : username).email(id + "@example.test").passwordHash("unused").role(role)
                .emailVerified(true).build());
        userIds.add(saved.getId());
        return saved;
    }
}
