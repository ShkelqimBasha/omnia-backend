package com.omnia.backend.repository;

import com.omnia.backend.entity.Order;
import com.omnia.backend.enums.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface OrderRepository
        extends JpaRepository<Order, Long> {

    List<Order> findByUserId(Long userId);

    List<Order> findByCheckoutGroupIdOrderByCheckoutSequence(Long checkoutGroupId);

    List<Order> findAllByOrderByCreatedAtDesc();

    List<Order> findAllByOrganizationIdOrderByCreatedAtDesc(
            Long organizationId
    );

    long countByOrganizationId(
            Long organizationId
    );

    long countByOrganizationIdAndStatusNotIn(
            Long organizationId,
            Collection<OrderStatus> statuses
    );

    long countByStatusNotIn(
            Collection<OrderStatus> statuses
    );

    @Query("""
            select count(distinct coalesce(cast(buyer.id as string), orders.shippingPhone))
            from Order orders
            left join orders.user buyer
            where orders.status <> :excludedStatus
            """)
    long countDistinctCustomersExcludingStatus(
            @Param("excludedStatus")
            OrderStatus excludedStatus
    );

    @Query("""
            select count(distinct coalesce(cast(buyer.id as string), orders.shippingPhone))
            from Order orders
            left join orders.user buyer
            where orders.organization.id = :organizationId
              and orders.status <> :excludedStatus
            """)
    long countDistinctCustomersByOrganizationIdExcludingStatus(
            @Param("organizationId")
            Long organizationId,
            @Param("excludedStatus")
            OrderStatus excludedStatus
    );}