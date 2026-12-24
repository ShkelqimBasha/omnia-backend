package com.omnia.backend.service.impl;

import com.omnia.backend.dto.request.CreateOrderRequest;
import com.omnia.backend.enums.DeliveryZone;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Decides the delivery zone of a checkout. The server reads it from the city; a zone the client sends
 * is only what the buyer was shown, so a different one is refused instead of charging another fee.
 */
public final class DeliveryZones {

    static final int MAX_ADDRESS = 500;
    private static final Set<String> TIRANA = Set.of("tirana", "tirane");
    private static final Set<String> COUNTRY = Set.of("shqiperi", "shqiperia", "albania");

    private DeliveryZones() {
    }

    /**
     * The zone of the request's {@code shippingCity}; without one (older clients), of the address line.
     *
     * @throws IllegalArgumentException when the client's zone is not that zone
     */
    public static DeliveryZone resolve(CreateOrderRequest request) {
        String city = request.getShippingCity();
        DeliveryZone zone = city == null || city.isBlank()
                ? ofAddress(request.getShippingAddress()) : ofCity(city);
        if (request.getDeliveryZone() != null && request.getDeliveryZone() != zone)
            throw new IllegalArgumentException(
                    "Zona e dërgesës nuk përputhet me qytetin. Kontrollo qytetin dhe provo përsëri.");
        return zone;
    }

    /** Tirana only when the whole text is its name (accents, case, post code and country aside). */
    static DeliveryZone ofCity(String city) {
        return TIRANA.contains(place(city)) ? DeliveryZone.TIRANA : DeliveryZone.OTHER;
    }

    /**
     * Tirana only when a whole part between commas is its name: "Rruga X 5, 1001 Tiranë, Shqipëri" is,
     * "Rruga e Tiranës 5, Durrës" is not. Anything unclear is another city.
     */
    static DeliveryZone ofAddress(String address) {
        if (address == null) return DeliveryZone.OTHER;
        return Arrays.stream(address.split("[,;\\r\\n]")).anyMatch(part -> TIRANA.contains(place(part)))
                ? DeliveryZone.TIRANA : DeliveryZone.OTHER;
    }

    /** The address the seller sees: the address line, with the city at the end unless a part of it is the city already. */
    static String addressLine(CreateOrderRequest request) {
        String address = request.getShippingAddress().trim();
        String city = request.getShippingCity() == null ? "" : request.getShippingCity().trim();
        String place = place(city);
        if (city.isEmpty() || address.toLowerCase(Locale.ROOT).endsWith(", " + city.toLowerCase(Locale.ROOT))
                || !place.isEmpty() && Arrays.stream(address.split("[,;\\r\\n]")).anyMatch(part -> samePlace(place(part), place)))
            return address;
        String line = address + ", " + city;
        if (line.length() > MAX_ADDRESS) throw new IllegalArgumentException("The delivery address is too long");
        return line;
    }

    private static boolean samePlace(String a, String b) {
        return a.equals(b) || TIRANA.contains(a) && TIRANA.contains(b);
    }

    /** Lower case without accents, digits, punctuation or the country's name. */
    private static String place(String text) {
        String plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        return Arrays.stream(plain.split("[^\\p{L}]+"))
                .filter(word -> !word.isEmpty() && !COUNTRY.contains(word))
                .collect(Collectors.joining(" "));
    }
}
