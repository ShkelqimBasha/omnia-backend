package com.omnia.backend.controller;

import com.omnia.backend.entity.User;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.service.impl.ShopFollows;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * "Ndiq dyqanin": a signed-in buyer follows a shop, everyone sees how many followers it has.
 * No notifications are sent.
 */
@RestController
public class ShopFollowController {

    private final ShopFollows follows;
    private final CurrentUserService current;

    public ShopFollowController(ShopFollows follows, CurrentUserService current) {
        this.follows = follows;
        this.current = current;
    }

    @PutMapping("/api/organizations/{organizationId}/follow")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ShopFollows.State> follow(@PathVariable long organizationId) {
        User user = current.requireCurrentUser();
        return ResponseEntity.ok(follows.follow(user.getId(), organizationId));
    }

    @DeleteMapping("/api/organizations/{organizationId}/follow")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ShopFollows.State> unfollow(@PathVariable long organizationId) {
        User user = current.requireCurrentUser();
        return ResponseEntity.ok(follows.unfollow(user.getId(), organizationId));
    }

    /** Public (SecurityConfig); {@code following} is true only for a signed-in follower. */
    @GetMapping("/api/organizations/{organizationId}/follow")
    public ResponseEntity<ShopFollows.State> state(@PathVariable long organizationId) {
        Long userId = current.findCurrentUser().map(User::getId).orElse(null);
        return ResponseEntity.ok(follows.state(userId, organizationId));
    }

    @GetMapping("/api/users/me/followed-shops")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<ShopFollows.FollowedShop>> followedShops() {
        User user = current.requireCurrentUser();
        return ResponseEntity.ok(follows.followedBy(user.getId()));
    }
}
