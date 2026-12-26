package com.omnia.backend.integration;

import com.omnia.backend.entity.Order;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.repository.OrderRepository;
import com.omnia.backend.repository.RoleRepository;
import com.omnia.backend.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Not @Transactional: the read-only transaction of a request must reach MySQL as in production. */
class CartAndOrderAccessIntegrationTest extends AbstractIntegrationTest {

    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private OrderRepository orderRepository;

    @AfterEach
    void tearDown() {
        deleteOrderData();
    }

    @Test
    void aUserWithoutACartGetsAnEmptyOne() throws Exception {
        User buyer = newUser();

        mockMvc.perform(get("/api/cart").with(user(buyer.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(buyer.getId()))
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void anotherUsersOrderIsForbidden() throws Exception {
        Order order = orderRepository.saveAndFlush(Order.builder().user(newUser())
                .totalAmount(BigDecimal.TEN).status(OrderStatus.PENDING).build());
        User other = newUser();

        mockMvc.perform(get("/api/orders/{id}", order.getId()).with(user(other.getEmail())))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/orders/{id}/cancel", order.getId()).with(user(other.getEmail())))
                .andExpect(status().isForbidden());
    }

    private User newUser() {
        String name = "ca_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.saveAndFlush(User.builder()
                .firstName("Test").lastName(name).username(name).email(name + "@example.com").passwordHash("hash")
                .role(roleRepository.findByName("USER").orElseThrow()).emailVerified(true).build());
    }
}
