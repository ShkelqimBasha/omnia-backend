package com.omnia.backend.integration;

import com.omnia.backend.entity.Address;
import com.omnia.backend.entity.Cart;
import com.omnia.backend.entity.CartItem;
import com.omnia.backend.entity.Category;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.Review;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.CategoryStatus;
import com.omnia.backend.enums.ProductStatus;
import com.omnia.backend.repository.AddressRepository;
import com.omnia.backend.repository.CartItemRepository;
import com.omnia.backend.repository.CartRepository;
import com.omnia.backend.repository.CategoryRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.ReviewRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Acting on another user's cart item, address or review is refused with 403 and changes nothing. */
class ForeignResourceAccessIntegrationTest extends AbstractIntegrationTest {

    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private ReviewRepository reviewRepository;

    private User owner;
    private User other;
    private Category category;
    private Product product;
    private Cart cart;
    private CartItem cartItem;
    private Address address;
    private Review review;

    @BeforeEach
    void setUp() {
        owner = newUser();
        other = newUser();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        category = categoryRepository.saveAndFlush(Category.builder()
                .name("Access category " + suffix).description("Access tests").status(CategoryStatus.ACTIVE).build());
        product = productRepository.saveAndFlush(Product.builder()
                .name("Access product " + suffix).description("Access tests").brand("Omnia")
                .price(BigDecimal.TEN).stock(5).category(category).status(ProductStatus.ACTIVE).build());
        cart = cartRepository.saveAndFlush(Cart.builder().user(owner).build());
        cartItem = cartItemRepository.saveAndFlush(CartItem.builder()
                .cart(cart).product(product).quantity(1).price(BigDecimal.TEN).build());
        address = addressRepository.saveAndFlush(Address.builder()
                .user(owner).country("Albania").city("Tirana").street("Rruga 1").zipCode("1001")
                .isDefault(false).build());
        review = reviewRepository.saveAndFlush(Review.builder()
                .user(owner).product(product).rating(5).comment("Mine").build());
    }

    @AfterEach
    void cleanUp() {
        reviewRepository.deleteById(review.getId());
        addressRepository.deleteById(address.getId());
        cartItemRepository.deleteById(cartItem.getId());
        // The refused cart requests roll back, so the other user never gets a cart of their own.
        cartRepository.deleteById(cart.getId());
        productRepository.deleteById(product.getId());
        categoryRepository.deleteById(category.getId());
        userRepository.deleteById(owner.getId());
        userRepository.deleteById(other.getId());
    }

    @Test
    void anotherUsersCartItemIsForbidden() throws Exception {
        mockMvc.perform(put("/api/cart/{id}", cartItem.getId()).with(user(other.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":3}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/cart/{id}", cartItem.getId()).with(user(other.getEmail())))
                .andExpect(status().isForbidden());

        assertThat(cartItemRepository.findById(cartItem.getId()).orElseThrow().getQuantity()).isEqualTo(1);
    }

    @Test
    void anotherUsersAddressIsForbidden() throws Exception {
        mockMvc.perform(put("/api/addresses/{id}", address.getId()).with(user(other.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"country\":\"Albania\",\"city\":\"Durres\",\"street\":\"Rruga 2\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/addresses/{id}", address.getId()).with(user(other.getEmail())))
                .andExpect(status().isForbidden());

        assertThat(addressRepository.findById(address.getId()).orElseThrow().getCity()).isEqualTo("Tirana");
    }

    @Test
    void anotherUsersReviewIsForbidden() throws Exception {
        mockMvc.perform(put("/api/reviews/{id}", review.getId()).with(user(other.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rating\":1,\"comment\":\"Theirs\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/reviews/{id}", review.getId()).with(user(other.getEmail())))
                .andExpect(status().isForbidden());

        assertThat(reviewRepository.findById(review.getId()).orElseThrow().getComment()).isEqualTo("Mine");
    }

    private User newUser() {
        String name = "fa_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.saveAndFlush(User.builder()
                .firstName("Test").lastName(name).username(name).email(name + "@example.com").passwordHash("hash")
                .role(roleRepository.findByName("USER").orElseThrow()).emailVerified(true).build());
    }
}
