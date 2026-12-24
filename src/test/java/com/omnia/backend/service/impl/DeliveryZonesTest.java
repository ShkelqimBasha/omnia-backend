package com.omnia.backend.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.enums.DeliveryZone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryZonesTest {

    private static CreateOrderRequest request(String address, String city, DeliveryZone zone) {
        return CreateOrderRequest.builder().shippingAddress(address).shippingCity(city).deliveryZone(zone).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Tiranë", "tirana", " TIRANË ", "Tirane\u0308", "1001 Tiranë", "Tirana, Albania", "Tiranë, Shqipëri"})
    void tiranaHoweverItIsWritten(String city) {
        assertEquals(DeliveryZone.TIRANA, DeliveryZones.ofCity(city));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Durrës", "Kamëz", "Kamëz, Tiranë", "Rruga e Tiranës", "Tiran", "Shqipëri", "1001", "-"})
    void everythingElseIsAnotherCity(String city) {
        assertEquals(DeliveryZone.OTHER, DeliveryZones.ofCity(city));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rruga e Durrësit 12, Tiranë", "Rruga X 5, 1001 Tiranë, Shqipëri", "Tirana, Rruga X 5", "Rruga X\nTirane"})
    void withoutACityTheAddressLineIsRead(String address) {
        assertEquals(DeliveryZone.TIRANA, DeliveryZones.resolve(request(address, null, null)));
        assertEquals(DeliveryZone.TIRANA, DeliveryZones.resolve(request(address, "  ", DeliveryZone.TIRANA)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rruga e Tiranës 5, Durrës", "Rruga Tirana 5, Vlorë", "Hotel Tirana, Shkodër", "Rruga X 5"})
    void aStreetNamedAfterTiranaIsNotTirana(String address) {
        assertEquals(DeliveryZone.OTHER, DeliveryZones.resolve(request(address, null, null)));
    }

    @Test
    void theCityDecidesAndAZoneThatContradictsItIsRefused() {
        assertEquals(DeliveryZone.OTHER, DeliveryZones.resolve(request("Rruga X, Tiranë", "Durrës", null)));
        assertEquals(DeliveryZone.TIRANA, DeliveryZones.resolve(request("Rruga X", "Tiranë", DeliveryZone.TIRANA)));
        assertThrows(IllegalArgumentException.class,
                () -> DeliveryZones.resolve(request("Rruga X", "Durrës", DeliveryZone.TIRANA)));
        assertThrows(IllegalArgumentException.class,
                () -> DeliveryZones.resolve(request("Rruga X", "Tiranë", DeliveryZone.OTHER)));
        assertThrows(IllegalArgumentException.class,
                () -> DeliveryZones.resolve(request("Rruga X 5", null, DeliveryZone.TIRANA)));
    }

    @Test
    void theCityIsAddedToTheAddressOnce() {
        assertEquals("Rruga X 5, Durrës", DeliveryZones.addressLine(request(" Rruga X 5 ", "Durrës", null)));
        assertEquals("Rruga X 5, 2001 Durres, Shqipëri",
                DeliveryZones.addressLine(request("Rruga X 5, 2001 Durres, Shqipëri", "Durrës", null)));
        assertEquals("Rruga X 5, Tirana", DeliveryZones.addressLine(request("Rruga X 5, Tirana", "Tiranë", null)));
        assertEquals("Rruga e Tiranës 5, Tiranë", DeliveryZones.addressLine(request("Rruga e Tiranës 5", "Tiranë", null)));
        assertEquals("Rruga X 5", DeliveryZones.addressLine(request("Rruga X 5", null, null)));
        assertThrows(IllegalArgumentException.class,
                () -> DeliveryZones.addressLine(request("x".repeat(495), "Durrës", null)));
    }

    /** Card and PayPal attempts are compared by a hash of the request's JSON. */
    @Test
    void aRequestWithoutTheNewFieldsKeepsItsJson() throws Exception {
        String json = new ObjectMapper().writeValueAsString(request("Rruga X 5", null, null));
        assertFalse(json.contains("shippingCity"));
        assertFalse(json.contains("deliveryZone"));
    }
}
