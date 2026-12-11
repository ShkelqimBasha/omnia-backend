package com.omnia.backend.controller;

import com.omnia.backend.entity.User;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.service.impl.CartReminders;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The web cart lives in the browser; it tells the server how much is in it so the buyer can be
 * reminded about it later. The server cart (Android) writes the same row itself.
 */
@RestController
@RequestMapping("/api/cart/reminder")
public class CartReminderController {

    public record Request(
            @NotNull @Min(0) @Max(CartReminders.MAX_ITEMS) Integer itemCount,
            Long productId
    ) {}

    private final CartReminders reminders;
    private final CurrentUserService current;

    public CartReminderController(CartReminders reminders, CurrentUserService current) {
        this.reminders = reminders;
        this.current = current;
    }

    /** {@code itemCount} 0 removes the reminder; anything else stores the cart as changed now. */
    @PutMapping
    public ResponseEntity<Void> put(@Valid @RequestBody Request request) {
        User user = current.requireCurrentUser();
        if (user.getStatus() != UserStatus.ACTIVE) throw new AccessDeniedException("Active account required");
        reminders.cartChanged(user.getId(), request.itemCount(), request.productId());
        return ResponseEntity.noContent().build();
    }
}
