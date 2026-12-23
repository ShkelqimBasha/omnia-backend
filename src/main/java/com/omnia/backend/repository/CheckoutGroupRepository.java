package com.omnia.backend.repository;

import com.omnia.backend.entity.CheckoutGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CheckoutGroupRepository
        extends JpaRepository<CheckoutGroup, Long> {

    Optional<CheckoutGroup> findByCheckoutReference(
            String checkoutReference
    );

    Optional<CheckoutGroup> findByGuestRequestKey(String guestRequestKey);

    /** Guest checkouts of this phone in the last 24 hours, cancelled ones included. */
    @org.springframework.data.jpa.repository.Query(value = "SELECT COUNT(*) FROM checkout_groups "
            + "WHERE guest_phone = :phone AND created_at >= CURRENT_TIMESTAMP - INTERVAL 24 HOUR", nativeQuery = true)
    long countRecentByGuestPhone(@org.springframework.data.repository.query.Param("phone") String phone);

    Optional<CheckoutGroup> findByIdAndUserId(
            Long checkoutGroupId,
            Long userId
    );
}