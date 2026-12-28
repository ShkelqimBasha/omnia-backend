package com.omnia.backend.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.omnia.backend.entity.Organization;
import com.omnia.backend.entity.Role;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrganizationStatus;
import com.omnia.backend.repository.OrganizationRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.security.jwt.JwtService;
import com.omnia.backend.security.service.SecureTokenService;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tokens: a shop's owner issues, lists and revokes them; a token opens the integration
 * API for its own shop and nothing else. Requests go through the real security filters, with real
 * JWTs for the people.
 */
class IntegrationTokenIntegrationTest extends AbstractIntegrationTest {

    private static final String SHOP_API = "/api/integrations/v1/shop";

    @Autowired private OrganizationRepository organizationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private JwtService jwtService;
    @Autowired private SecureTokenService secureTokens;
    @Autowired private JdbcTemplate jdbc;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> organizationIds = new ArrayList<>();

    private User owner;
    private User admin;
    private User stranger;
    private Organization shop;
    private Organization otherShop;
    private User otherOwner;

    @BeforeEach
    void setUp() {
        owner = saveUser();
        admin = saveUser();
        stranger = saveUser();
        otherOwner = saveUser();
        shop = saveShop();
        otherShop = saveShop();
        member(shop, owner, "OWNER");
        member(shop, admin, "ADMIN");
        member(otherShop, otherOwner, "OWNER");
    }

    @AfterEach
    void cleanUp() {
        for (Long organizationId : organizationIds) {
            jdbc.update("DELETE FROM integration_tokens WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organization_members WHERE organization_id = ?", organizationId);
            jdbc.update("DELETE FROM organizations WHERE id = ?", organizationId);
        }
        for (Long userId : userIds) {
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    void theOwnerCreatesATokenAndSeesItsRawValueOnlyOnce() throws Exception {
        MvcResult created = create(owner, shop, "Stoku", "PRODUCTS_WRITE", "STOCK_WRITE")
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.info.name").value("Stoku"))
                .andExpect(jsonPath("$.info.scopes[0]").value("PRODUCTS_WRITE"))
                .andExpect(jsonPath("$.info.scopes[1]").value("STOCK_WRITE"))
                .andReturn();
        String raw = body(created).get("token").asText();
        assertThat(raw).startsWith("omk_").hasSizeGreaterThan(40);

        // Stored as a hash only.
        assertThat(jdbc.queryForObject("SELECT token_hash FROM integration_tokens WHERE organization_id = ?",
                String.class, shop.getId())).isEqualTo(secureTokens.hashToken(raw)).doesNotContain(raw);

        String listed = mockMvc.perform(get(tokensPath(shop)).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tokenPrefix").value(raw.substring(0, 10)))
                .andExpect(jsonPath("$[0].revokedAt").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(listed).doesNotContain(raw).doesNotContain(secureTokens.hashToken(raw));
    }

    @Test
    void aTokenOpensTheIntegrationApiForItsOwnShop() throws Exception {
        String raw = token(owner, shop, "ORDERS_READ");
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(shop.getId()))
                .andExpect(jsonPath("$.name").value(shop.getName()))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.scopes.length()").value(1))
                .andExpect(jsonPath("$.scopes[0]").value("ORDERS_READ"));
        assertThat(jdbc.queryForObject("SELECT last_used_at IS NOT NULL FROM integration_tokens WHERE organization_id = ?",
                Boolean.class, shop.getId())).isTrue();
    }

    @Test
    void theIntegrationApiRefusesEverythingThatIsNotAValidToken() throws Exception {
        mockMvc.perform(get(SHOP_API)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer omk_" + "a".repeat(43)))
                .andExpect(status().isUnauthorized());
        // A person's own sign-in, even the owner's, is not an integration token.
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenOpensNothingOutsideTheIntegrationApi() throws Exception {
        String raw = token(owner, shop, "PRODUCTS_WRITE", "STOCK_WRITE", "ORDERS_READ", "ORDERS_WRITE");
        String header = "Bearer " + raw;
        mockMvc.perform(get("/api/organizations").header(HttpHeaders.AUTHORIZATION, header))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/organizations/{id}/orders", shop.getId()).header(HttpHeaders.AUTHORIZATION, header))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(tokensPath(shop)).header(HttpHeaders.AUTHORIZATION, header))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(tokensPath(shop)).header(HttpHeaders.AUTHORIZATION, header)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\",\"scopes\":[\"ORDERS_READ\"]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aRevokedTokenStopsWorkingAtOnce() throws Exception {
        MvcResult created = create(owner, shop, "Porositë", "ORDERS_READ").andExpect(status().isCreated()).andReturn();
        String raw = body(created).get("token").asText();
        long id = body(created).get("info").get("id").asLong();
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw)).andExpect(status().isOk());

        mockMvc.perform(delete(tokensPath(shop) + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw))
                .andExpect(status().isUnauthorized());

        // Revoking again changes nothing, and the token stays listed as revoked.
        mockMvc.perform(delete(tokensPath(shop) + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(tokensPath(shop)).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(jsonPath("$[0].revokedAt").exists());
    }

    @Test
    void aTokenOfASuspendedShopStopsWorking() throws Exception {
        String raw = token(owner, shop, "ORDERS_READ");
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", shop.getId());
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyTheOwnerOfTheShopManagesItsTokens() throws Exception {
        create(admin, shop, "x", "ORDERS_READ").andExpect(status().isForbidden());
        create(stranger, shop, "x", "ORDERS_READ").andExpect(status().isForbidden());
        create(otherOwner, shop, "x", "ORDERS_READ").andExpect(status().isForbidden());
        mockMvc.perform(get(tokensPath(shop)).header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(tokensPath(shop))).andExpect(status().isUnauthorized());

        MvcResult created = create(owner, shop, "Imi", "ORDERS_READ").andExpect(status().isCreated()).andReturn();
        long id = body(created).get("info").get("id").asLong();
        String raw = body(created).get("token").asText();

        // Another shop's owner cannot revoke it, neither through this shop's path nor through their own.
        mockMvc.perform(delete(tokensPath(shop) + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(otherOwner)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(tokensPath(otherShop) + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(otherOwner)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM integration_tokens WHERE organization_id = ?",
                Integer.class, otherShop.getId())).isZero();
    }

    @Test
    void aShopHasAtMostFiveActiveTokensAndBadRequestsAreRefused() throws Exception {
        long first = 0;
        for (int i = 1; i <= 5; i++) {
            MvcResult created = create(owner, shop, "Çelësi " + i, "ORDERS_READ").andExpect(status().isCreated()).andReturn();
            if (i == 1) first = body(created).get("info").get("id").asLong();
        }
        create(owner, shop, "Çelësi 6", "ORDERS_READ").andExpect(status().isBadRequest());

        // Revoking one makes room again.
        mockMvc.perform(delete(tokensPath(shop) + "/" + first).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNoContent());
        create(owner, shop, "Çelësi 6", "ORDERS_READ").andExpect(status().isCreated());

        create(otherOwner, otherShop, "", "ORDERS_READ").andExpect(status().isBadRequest());
        create(otherOwner, otherShop, "Pa leje").andExpect(status().isBadRequest());
        create(otherOwner, otherShop, "Leje e panjohur", "EVERYTHING").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM integration_tokens WHERE organization_id = ?",
                Integer.class, otherShop.getId())).isZero();
    }

    @Test
    void repeatedWrongTokensFromOneAddressAreSlowedDown() throws Exception {
        String address = "203.0.113." + (1 + (int) (Math.random() * 250));
        int refused = 0;
        for (int i = 0; i < 25; i++) {
            int status = mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer omk_wrong" + i)
                            .with(request -> {
                                request.setRemoteAddr(address);
                                return request;
                            }))
                    .andReturn().getResponse().getStatus();
            if (status == 429) refused++;
            else assertThat(status).isEqualTo(401);
        }
        assertThat(refused).isEqualTo(5);

        // A valid token from that address is held back too, until the window passes.
        String raw = token(owner, shop, "ORDERS_READ");
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw).with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                }))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        mockMvc.perform(get(SHOP_API).header(HttpHeaders.AUTHORIZATION, "Bearer " + raw)).andExpect(status().isOk());
    }

    // ----------------------------------------------------------------- helpers

    private String tokensPath(Organization organization) {
        return "/api/organizations/" + organization.getId() + "/integration-tokens";
    }

    private ResultActions create(User user, Organization organization, String name, String... scopes) throws Exception {
        String list = scopes.length == 0 ? "" : "\"" + String.join("\",\"", scopes) + "\"";
        return mockMvc.perform(post(tokensPath(organization))
                .header(HttpHeaders.AUTHORIZATION, bearer(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":" + objectMapper.writeValueAsString(name) + ",\"scopes\":[" + list + "]}"));
    }

    private String token(User user, Organization organization, String... scopes) throws Exception {
        return body(create(user, organization, "Test", scopes).andExpect(status().isCreated()).andReturn())
                .get("token").asText();
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user.getEmail());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void member(Organization organization, User user, String role) {
        jdbc.update("INSERT INTO organization_members(organization_id, user_id, membership_role, status) VALUES(?,?,?,'ACTIVE')",
                organization.getId(), user.getId(), role);
    }

    private Organization saveShop() {
        String id = UUID.randomUUID().toString();
        Organization saved = organizationRepository.saveAndFlush(Organization.builder()
                .name("Token shop " + id).slug("token-shop-" + id).status(OrganizationStatus.ACTIVE).build());
        organizationIds.add(saved.getId());
        return saved;
    }

    private User saveUser() {
        Role role = roleRepository.findByName("USER")
                .orElseGet(() -> roleRepository.saveAndFlush(Role.builder().name("USER").build()));
        String id = "tok" + UUID.randomUUID().toString().replace("-", "");
        User saved = userRepository.saveAndFlush(User.builder().firstName("Token").lastName("Tester").username(id)
                .email(id + "@example.test").passwordHash("unused").role(role).emailVerified(true).build());
        userIds.add(saved.getId());
        return saved;
    }
}
