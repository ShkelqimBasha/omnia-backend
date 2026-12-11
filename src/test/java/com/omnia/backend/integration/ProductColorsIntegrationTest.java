package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryKind;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.CategoryRepository;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Colours end to end on real MySQL (schema of V66): the seller lists colours with a size
 * list each, the buyer picks a (colour, size), checkout takes its stock, the order line names
 * both; a client that does not know colours cannot drop them.
 * Not @Transactional: every request commits as in production.
 */
class ProductColorsIntegrationTest extends AbstractIntegrationTest {

    private static final String ADMIN = "colors-admin@example.com";
    private static final String BUYER = "colors-buyer@example.com";

    private static final String PINK_AND_BLACK =
            ",\"colors\":[{\"name\":\"Rozë\",\"hex\":\"#FDBEC2\"},{\"name\":\"E zezë\",\"hex\":\"#000000\"}]"
                    + ",\"sizes\":[{\"value\":\"L\",\"stock\":1,\"color\":\"E zezë\"},"
                    + "{\"value\":\"L\",\"stock\":2,\"color\":\"rozë\"},{\"value\":\"m\",\"stock\":3,\"color\":\"Rozë\"}]";

    @Autowired private CategoryRepository categoryRepository;
    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JdbcTemplate jdbc;

    private Category clothing;
    private Category general;
    private Organization seller;
    private final List<Long> products = new ArrayList<>();

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        if (userRepository.findByEmail(ADMIN).isEmpty()) {
            userRepository.saveAndFlush(User.builder().firstName("Admin").lastName("Ngjyra")
                    .username("colors_admin").email(ADMIN).passwordHash("hash")
                    .role(roleRepository.findByName("ADMIN").orElseThrow()).emailVerified(true).build());
        }
        if (userRepository.findByEmail(BUYER).isEmpty()) {
            userRepository.saveAndFlush(User.builder().firstName("Ana").lastName("Blerëse")
                    .username("colors_buyer").email(BUYER).passwordHash("hash")
                    .role(roleRepository.findByName("USER").orElseThrow()).emailVerified(true).build());
        }
        seller = organizationRepository.save(Organization.builder().name("Butiku " + suffix)
                .slug("butiku-" + suffix).status(OrganizationStatus.ACTIVE).build());
        clothing = categoryRepository.save(Category.builder().name("Veshje " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.CLOTHING).build());
        general = categoryRepository.save(Category.builder().name("Shtëpi " + suffix)
                .status(CategoryStatus.ACTIVE).kind(CategoryKind.GENERAL).build());
    }

    @AfterEach
    void tearDown() {
        Long buyerId = userRepository.findByEmail(BUYER).orElseThrow().getId();
        jdbc.update("DELETE FROM cart_items WHERE cart_id IN (SELECT id FROM cart WHERE user_id = ?)", buyerId);
        jdbc.update("DELETE FROM order_status_history WHERE order_id IN (SELECT id FROM orders WHERE user_id = ?)", buyerId);
        jdbc.update("DELETE FROM orders WHERE user_id = ?", buyerId);
        jdbc.update("DELETE FROM checkout_groups WHERE user_id = ?", buyerId);
        for (Long product : products) {
            jdbc.update("DELETE FROM products WHERE id = ?", product);
        }
        categoryRepository.deleteAll(List.of(clothing, general));
        organizationRepository.delete(seller);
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

    private long createProduct(String body) throws Exception {
        JsonNode created = body(json(ADMIN, post("/api/products"), body).andExpect(status().isCreated()));
        long id = created.get("id").asLong();
        products.add(id);
        return id;
    }

    private String productJson(long categoryId, String extra) {
        return "{\"name\":\"Fustan veror\",\"price\":20.00,\"categoryId\":" + categoryId
                + ",\"organizationId\":" + seller.getId() + extra + "}";
    }

    private static String checkout(String items) {
        return "{\"shippingName\":\"Ana\",\"shippingEmail\":\"ana@example.com\",\"shippingPhone\":\"+355690000000\","
                + "\"shippingAddress\":\"Rruga e Kavajës, Tiranë\",\"items\":[" + items + "]}";
    }

    private int rowStock(long variantId) {
        return jdbc.queryForObject("SELECT stock FROM product_variants WHERE id = ?", Integer.class, variantId);
    }

    private List<String> rows(long productId) {
        return jdbc.queryForList("SELECT CONCAT(color, '/', variant_value, ':', stock) FROM product_variants "
                + "WHERE product_id = ? ORDER BY color, variant_value", String.class, productId);
    }

    private List<String> colorRows(long productId) {
        return jdbc.queryForList("SELECT CONCAT(name, ' ', hex, ' ', COALESCE(image_id, 'null')) "
                + "FROM product_colors WHERE product_id = ? ORDER BY position", String.class, productId);
    }

    private long addPhoto(long productId, String url) {
        jdbc.update("INSERT INTO product_images (product_id, image_url, is_primary, sort_order) VALUES (?, ?, 0, 1)",
                productId, url);
        return jdbc.queryForObject("SELECT id FROM product_images WHERE product_id = ? AND image_url = ?",
                Long.class, productId, url);
    }

    @Test
    void sellerListsColoursBuyerPicksOneCheckoutTakesItAndCancelPutsItBack() throws Exception {
        long dress = createProduct(productJson(clothing.getId(), ",\"stock\":99" + PINK_AND_BLACK));

        // Public product payload, no login: colours in their order, one size entry per (colour, size).
        JsonNode product = body(mockMvc.perform(get("/api/products/{id}", dress))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sizeRequired").value(true))
                .andExpect(jsonPath("$.stock").value(6))
                .andExpect(jsonPath("$.colors.length()").value(2))
                .andExpect(jsonPath("$.colors[0].name").value("Rozë"))
                .andExpect(jsonPath("$.colors[0].hex").value("#fdbec2"))
                .andExpect(jsonPath("$.colors[0].imageUrl").isEmpty())
                .andExpect(jsonPath("$.colors[1].name").value("E zezë"))
                .andExpect(jsonPath("$.sizes.length()").value(3))
                .andExpect(jsonPath("$.sizes[0].label").value("Rozë · M"))
                .andExpect(jsonPath("$.sizes[0].sizeLabel").value("M"))
                .andExpect(jsonPath("$.sizes[0].value").value("M"))
                .andExpect(jsonPath("$.sizes[0].color").value("Rozë"))
                .andExpect(jsonPath("$.sizes[0].stock").value(3))
                .andExpect(jsonPath("$.sizes[1].label").value("Rozë · L"))
                .andExpect(jsonPath("$.sizes[2].label").value("E zezë · L"))
                .andExpect(jsonPath("$.sizes[2].color").value("E zezë"))
                .andExpect(jsonPath("$.attributes.color").value("Rozë, E zezë")));
        long pinkM = product.get("sizes").get(0).get("id").asLong();
        long pinkL = product.get("sizes").get(1).get("id").asLong();
        long blackL = product.get("sizes").get(2).get("id").asLong();
        assertEquals(List.of("E zezë/L:1", "Rozë/L:2", "Rozë/M:3"), rows(dress));
        assertEquals(List.of("Rozë #fdbec2 null", "E zezë #000000 null"), colorRows(dress));

        // The catalogue list carries the same payload, and the colour filter finds the product.
        String category = clothing.getId().toString();
        mockMvc.perform(get("/api/products").param("categoryId", category))
                .andExpect(jsonPath("$.content[0].colors.length()").value(2))
                .andExpect(jsonPath("$.content[0].sizes.length()").value(3));
        mockMvc.perform(get("/api/products").param("categoryId", category).param("attr.color", "zezë"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));
        mockMvc.perform(get("/api/products").param("categoryId", category).param("attr.color", "gjelbër"))
                .andExpect(jsonPath("$.content.length()").value(0));
        mockMvc.perform(get("/api/products").param("categoryId", category).param("sizes", "M"))
                .andExpect(jsonPath("$.content.length()").value(1));

        // Cart: as with plain sizes, by variantId; the label names colour and size.
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"quantity\":1}")
                .andExpect(status().isBadRequest());
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"variantId\":" + blackL + ",\"quantity\":2}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("E zezë · L")));
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"variantId\":" + pinkL + ",\"quantity\":1}")
                .andExpect(status().isOk());
        as(BUYER, get("/api/cart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.variantId == " + pinkL + ")].sizeLabel").value("Rozë · L"))
                .andExpect(jsonPath("$.items[?(@.variantId == " + pinkL + ")].availableStock").value(2));

        // Checkout takes stock from the (colour, size) row only.
        JsonNode placed = body(json(BUYER, post("/api/orders/checkout"), checkout(
                "{\"productId\":" + dress + ",\"variantId\":" + pinkM + ",\"quantity\":2},"
                        + "{\"productId\":" + dress + ",\"variantId\":" + blackL + ",\"quantity\":1}"))
                .andExpect(status().isCreated()));
        assertEquals(1, rowStock(pinkM));
        assertEquals(2, rowStock(pinkL));
        assertEquals(0, rowStock(blackL));
        long orderId = placed.get("orders").get(0).get("id").asLong();
        assertEquals("Ngjyra: Rozë · Masa: M", jdbc.queryForObject(
                "SELECT variant_info FROM order_items WHERE order_id = ? AND variant_id = ?",
                String.class, orderId, pinkM));
        as(BUYER, get("/api/orders/{id}", orderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.variantId == " + blackL + ")].variantInfo")
                        .value("Ngjyra: E zezë · Masa: L"));

        // Cancelling puts the stock back on the same rows.
        as(BUYER, patch("/api/orders/{id}/cancel", orderId)).andExpect(status().isOk());
        assertEquals(3, rowStock(pinkM));
        assertEquals(1, rowStock(blackL));
        assertEquals(6, jdbc.queryForObject("SELECT stock FROM products WHERE id = ?", Integer.class, dress));
    }

    @Test
    void aClientThatDoesNotKnowColoursCannotDropThem() throws Exception {
        long dress = createProduct(productJson(clothing.getId(), PINK_AND_BLACK));

        // The released app: sizes without colours, no "colors" field.
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"sizes\":[{\"value\":\"M\",\"stock\":9},{\"value\":\"L\",\"stock\":9}]"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("Ky produkt ka ngjyra")));
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(), ",\"stock\":5,\"sizes\":[]"))
                .andExpect(status().isBadRequest());
        // The endpoints for one size at a time.
        long anyRow = jdbc.queryForObject(
                "SELECT MIN(id) FROM product_variants WHERE product_id = ?", Long.class, dress);
        String oneSize = "{\"variantName\":\"SIZE\",\"variantValue\":\"XL\",\"stock\":1}";
        json(ADMIN, post("/api/product-variants/product/{id}", dress), oneSize)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ky produkt ka ngjyra: ndryshoji masat nga forma e produktit"));
        json(ADMIN, put("/api/product-variants/{id}", anyRow), oneSize).andExpect(status().isBadRequest());
        as(ADMIN, delete("/api/product-variants/{id}", anyRow)).andExpect(status().isBadRequest());
        assertEquals(List.of("E zezë/L:1", "Rozë/L:2", "Rozë/M:3"), rows(dress));
        assertEquals(2, colorRows(dress).size());

        // Editing the other fields without sizes and colours keeps both.
        json(ADMIN, put("/api/products/{id}", dress),
                "{\"name\":\"Fustan i ri\",\"price\":25.00,\"stock\":1,\"categoryId\":" + clothing.getId()
                        + ",\"organizationId\":" + seller.getId() + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Fustan i ri"))
                .andExpect(jsonPath("$.stock").value(6))
                .andExpect(jsonPath("$.colors.length()").value(2))
                .andExpect(jsonPath("$.sizes.length()").value(3))
                .andExpect(jsonPath("$.attributes.color").value("Rozë, E zezë"));

        // Colours without sizes, and sizes that do not fit the colours, are refused.
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"colors\":[{\"name\":\"Blu\",\"hex\":\"#0000ff\"}]"))
                .andExpect(status().isBadRequest());
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"colors\":[{\"name\":\"Blu\",\"hex\":\"blue\"}],\"sizes\":[{\"value\":\"M\",\"stock\":1,\"color\":\"Blu\"}]"))
                .andExpect(status().isBadRequest());
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"colors\":[{\"name\":\"Blu\",\"hex\":\"#0000ff\"}],\"sizes\":[{\"value\":\"M\",\"stock\":1}]"))
                .andExpect(status().isBadRequest());
        json(ADMIN, post("/api/products"), productJson(general.getId(),
                ",\"stock\":1,\"colors\":[{\"name\":\"Blu\",\"hex\":\"#0000ff\"}],\"sizes\":[]"))
                .andExpect(status().isBadRequest());
        assertEquals(List.of("E zezë/L:1", "Rozë/L:2", "Rozë/M:3"), rows(dress));
    }

    @Test
    void sellerReplacesColoursLinksAPhotoAndDeletingThePhotoOnlyUnlinksIt() throws Exception {
        long dress = createProduct(productJson(clothing.getId(), PINK_AND_BLACK));
        long other = createProduct(productJson(general.getId(), ",\"stock\":1"));
        long photo = addPhoto(dress, "https://img.example/roze.jpg");
        long foreignPhoto = addPhoto(other, "https://img.example/tjeter.jpg");
        JsonNode before = body(mockMvc.perform(get("/api/products/{id}", dress)));
        long pinkM = before.get("sizes").get(0).get("id").asLong();
        long pinkL = before.get("sizes").get(1).get("id").asLong();

        // The buyer holds Rozë · L in the cart; the seller then drops that size and the black colour.
        json(BUYER, post("/api/cart"), "{\"productId\":" + dress + ",\"variantId\":" + pinkL + ",\"quantity\":1}")
                .andExpect(status().isOk());

        // A photo of another product is refused.
        String sizes = ",\"sizes\":[{\"value\":\"M\",\"stock\":4,\"color\":\"Rozë\"},"
                + "{\"value\":\"S\",\"stock\":2,\"color\":\"Blu\"}]";
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"colors\":[{\"name\":\"Blu\",\"hex\":\"#0000FF\"},{\"name\":\"Rozë\",\"hex\":\"#fdbec2\",\"imageId\":"
                        + foreignPhoto + "}]" + sizes))
                .andExpect(status().isBadRequest());
        assertEquals(List.of("E zezë/L:1", "Rozë/L:2", "Rozë/M:3"), rows(dress), "a refused update writes nothing");

        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"colors\":[{\"name\":\"Blu\",\"hex\":\"#0000FF\"},{\"name\":\"Rozë\",\"hex\":\"#fdbec2\",\"imageId\":"
                        + photo + "}]" + sizes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colors.length()").value(2))
                .andExpect(jsonPath("$.colors[0].name").value("Blu"))
                .andExpect(jsonPath("$.colors[1].imageUrl").value("https://img.example/roze.jpg"))
                .andExpect(jsonPath("$.imageUrls[0]").value("https://img.example/roze.jpg"))
                .andExpect(jsonPath("$.sizes.length()").value(3))
                .andExpect(jsonPath("$.sizes[0].label").value("Blu · S"))
                .andExpect(jsonPath("$.sizes[1].id").value(pinkM))
                .andExpect(jsonPath("$.sizes[1].stock").value(4))
                .andExpect(jsonPath("$.sizes[2].id").value(pinkL))
                .andExpect(jsonPath("$.sizes[2].stock").value(0))
                .andExpect(jsonPath("$.stock").value(6))
                .andExpect(jsonPath("$.attributes.color").value("Blu, Rozë"));
        assertEquals(List.of("Blu/S:2", "Rozë/L:0", "Rozë/M:4"), rows(dress));
        assertEquals(List.of("Blu #0000ff null", "Rozë #fdbec2 " + photo), colorRows(dress));

        // Deleting the photo leaves the colour, without a photo.
        as(ADMIN, delete("/api/product-images/{id}", photo)).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/products/{id}", dress))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colors.length()").value(2))
                .andExpect(jsonPath("$.colors[1].name").value("Rozë"))
                .andExpect(jsonPath("$.colors[1].imageUrl").isEmpty())
                .andExpect(jsonPath("$.imageUrls.length()").value(0));
        assertEquals(List.of("Blu #0000ff null", "Rozë #fdbec2 null"), colorRows(dress));

        // Stock only: sizes with their colours, no "colors" field.
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"sizes\":[{\"value\":\"M\",\"stock\":1,\"color\":\"rozë\"},{\"value\":\"S\",\"stock\":7,\"color\":\"Blu\"}]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colors.length()").value(2))
                .andExpect(jsonPath("$.stock").value(8));

        // "colors": [] removes the colours; the sizes of the request are plain sizes again.
        json(ADMIN, put("/api/products/{id}", dress), productJson(clothing.getId(),
                ",\"colors\":[],\"sizes\":[{\"value\":\"M\",\"stock\":5}]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colors.length()").value(0))
                .andExpect(jsonPath("$.sizes.length()").value(1))
                .andExpect(jsonPath("$.sizes[0].label").value("M"))
                .andExpect(jsonPath("$.sizes[0].color").isEmpty())
                .andExpect(jsonPath("$.stock").value(5))
                .andExpect(jsonPath("$.attributes").isEmpty());
        // The row the cart still holds stays, sold out and not listed.
        assertEquals(List.of("/M:5", "Rozë/L:0"), rows(dress));
        assertEquals(List.of(), colorRows(dress));
        as(BUYER, get("/api/cart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].availableStock").value(0));

        // Moving to a category without sizes drops everything.
        json(ADMIN, put("/api/products/{id}", dress), productJson(general.getId(), ",\"stock\":3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sizeRequired").value(false))
                .andExpect(jsonPath("$.stock").value(3));
        assertEquals(List.of(), rows(dress));
    }

    @Test
    void aProductWithoutColoursAnswersAsBeforePlusEmptyColours() throws Exception {
        long shirt = createProduct(productJson(clothing.getId(),
                ",\"sizes\":[{\"value\":\"L\",\"stock\":1},{\"value\":\"m\",\"stock\":3}]"));

        mockMvc.perform(get("/api/products/{id}", shirt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colors.length()").value(0))
                .andExpect(jsonPath("$.sizes.length()").value(2))
                .andExpect(jsonPath("$.sizes[0].label").value("M"))
                .andExpect(jsonPath("$.sizes[0].sizeLabel").value("M"))
                .andExpect(jsonPath("$.sizes[0].color").isEmpty())
                .andExpect(jsonPath("$.attributes").isEmpty());
        assertEquals(List.of("/L:1", "/M:3"), rows(shirt));

        // "colors": [] on a product without colours changes nothing, with or without sizes.
        json(ADMIN, put("/api/products/{id}", shirt), productJson(clothing.getId(), ",\"colors\":[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sizes.length()").value(2));
        // A colour on a size needs the colour to be listed.
        json(ADMIN, put("/api/products/{id}", shirt), productJson(clothing.getId(),
                ",\"sizes\":[{\"value\":\"M\",\"stock\":1,\"color\":\"Rozë\"}]"))
                .andExpect(status().isBadRequest());
        assertEquals(List.of("/L:1", "/M:3"), rows(shirt));
    }

    @Test
    void v66KeepsOneRowPerProductSizeAndColour() throws Exception {
        long shirt = createProduct(productJson(clothing.getId(), ",\"sizes\":[{\"value\":\"M\",\"stock\":1}]"));
        String insert = "INSERT INTO product_variants (product_id, variant_name, variant_value, color, stock) "
                + "VALUES (?, 'SIZE', 'M', ?, 0)";

        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(insert, shirt, ""));
        jdbc.update(insert, shirt, "Rozë");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(insert, shirt, "Rozë"));
        // Colour names compare exactly: an accent makes another colour.
        jdbc.update(insert, shirt, "Roze");
        assertEquals(3, rows(shirt).size());
        // A row inserted without the column has no colour.
        assertNull(jdbc.queryForObject("SELECT NULLIF(color, '') FROM product_variants WHERE product_id = ? "
                + "AND color = ''", String.class, shirt));

        jdbc.update("INSERT INTO product_colors (product_id, name, hex, position) VALUES (?, 'Rozë', '#fdbec2', 0)", shirt);
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "INSERT INTO product_colors (product_id, name, hex, position) VALUES (?, 'Rozë', '#000000', 1)", shirt));
        // Colours and rows go with the product.
        jdbc.update("DELETE FROM products WHERE id = ?", shirt);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM product_colors WHERE product_id = ?",
                Integer.class, shirt));
    }
}
