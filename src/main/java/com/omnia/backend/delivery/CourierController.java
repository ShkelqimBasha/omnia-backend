package com.omnia.backend.delivery;

import jakarta.validation.constraints.Positive;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Couriers and deliveries (see CourierService for who may do what). */
@RestController
@Validated
public class CourierController {

    private final CourierService service;

    public CourierController(CourierService service) {
        this.service = service;
    }

    public record AddCourier(String login) {
    }

    public record Assign(Long courierId) {
    }

    // ---- the courier

    @GetMapping("/api/courier/deliveries")
    public List<CourierService.DeliveryView> mine() {
        return service.myDeliveries();
    }

    @PostMapping("/api/courier/deliveries/{orderId}/status")
    public CourierService.DeliveryView update(@PathVariable @Positive long orderId,
                                              @RequestBody CourierService.StatusRequest request) {
        return service.update(orderId, request);
    }

    @GetMapping("/api/courier/cash")
    public CourierService.CashView myCash() {
        return service.myCash();
    }

    // ---- the buyer

    /** 204 when the order has no courier (yet). */
    @GetMapping("/api/orders/{orderId}/courier")
    public ResponseEntity<CourierService.BuyerView> buyer(@PathVariable @Positive long orderId) {
        CourierService.BuyerView view = service.forBuyer(orderId);
        return view == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view);
    }

    // ---- Omnia (SUPER_ADMIN, checked in the service)

    @PostMapping("/api/admin/couriers/{id}/handovers")
    public CourierService.CourierView omniaHandover(@PathVariable @Positive long id,
                                                    @RequestBody CourierService.HandoverRequest body) {
        return service.handoverToOmnia(id, body);
    }

    @GetMapping("/api/admin/couriers")
    public List<CourierService.CourierView> omnia() {
        return service.omniaCouriers();
    }

    @PostMapping("/api/admin/couriers")
    public CourierService.CourierView addOmnia(@RequestBody AddCourier body) {
        return service.addOmniaCourier(body == null ? null : body.login());
    }

    @DeleteMapping("/api/admin/couriers/{id}")
    public ResponseEntity<Void> removeOmnia(@PathVariable @Positive long id) {
        service.removeOmniaCourier(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/admin/deliveries")
    public List<CourierService.DeliverySummary> adminDeliveries() {
        return service.forAdmin();
    }

    @PutMapping("/api/admin/orders/{orderId}/courier")
    public ResponseEntity<?> assignAsAdmin(@PathVariable @Positive long orderId, @RequestBody Assign body) {
        CourierService.DeliverySummary result = service.assignAsAdmin(orderId, body == null ? null : body.courierId());
        return result == null ? ResponseEntity.ok(Map.of("assigned", false)) : ResponseEntity.ok(result);
    }

    // ---- a shop

    @GetMapping("/api/organizations/{organizationId}/couriers")
    public List<CourierService.CourierView> shop(@PathVariable @Positive long organizationId) {
        return service.shopCouriers(organizationId);
    }

    @PostMapping("/api/organizations/{organizationId}/couriers")
    public CourierService.CourierView addShop(@PathVariable @Positive long organizationId, @RequestBody AddCourier body) {
        return service.addShopCourier(organizationId, body == null ? null : body.login());
    }

    @DeleteMapping("/api/organizations/{organizationId}/couriers/{id}")
    public ResponseEntity<Void> removeShop(@PathVariable @Positive long organizationId, @PathVariable @Positive long id) {
        service.removeShopCourier(organizationId, id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/organizations/{organizationId}/couriers/{id}/handovers")
    public CourierService.CourierView shopHandover(@PathVariable @Positive long organizationId, @PathVariable @Positive long id,
                                                   @RequestBody CourierService.HandoverRequest body) {
        return service.handoverToShop(organizationId, id, body);
    }

    @GetMapping("/api/organizations/{organizationId}/deliveries")
    public List<CourierService.DeliverySummary> shopDeliveries(@PathVariable @Positive long organizationId) {
        return service.forShop(organizationId);
    }

    @PutMapping("/api/organizations/{organizationId}/orders/{orderId}/courier")
    public ResponseEntity<?> assignAsShop(@PathVariable @Positive long organizationId, @PathVariable @Positive long orderId,
                                          @RequestBody Assign body) {
        CourierService.DeliverySummary result = service.assignAsShop(organizationId, orderId, body == null ? null : body.courierId());
        return result == null ? ResponseEntity.ok(Map.of("assigned", false)) : ResponseEntity.ok(result);
    }
}
