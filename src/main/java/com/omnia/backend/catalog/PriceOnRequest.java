package com.omnia.backend.catalog;

import com.omnia.backend.common.ClientFeatures;
import com.omnia.backend.common.exception.ConflictException;
import com.omnia.backend.entity.Product;

import java.math.BigDecimal;

/**
 * "Na shkruani për çmimin": a product listed without a price ({@code products.price_on_request}).
 * It is stored with price 0.00 and no discount, is never sold, and is shown only to clients that
 * know how to show it.
 */
public final class PriceOnRequest {

    /** Feature token (header X-Omnia-Features) of clients that show "Na shkruani për çmimin" instead of a price. */
    public static final String FEATURE = "price-on-request";

    /** Answer (HTTP 409) of every purchase path. */
    public static final String NOT_FOR_SALE_MESSAGE =
            "Ky produkt shitet vetëm me kërkesë. Shkruaji shitësit për çmimin.";

    /** What is stored in {@code products.price} for such a product. */
    public static final BigDecimal STORED_PRICE = new BigDecimal("0.00");

    private PriceOnRequest() {
    }

    public static boolean is(Product product) {
        return product != null && product.isPriceOnRequest();
    }

    /** Whether the client of the current request named the feature; false outside a request. */
    public static boolean clientKnows() {
        return ClientFeatures.currentRequestHas(FEATURE);
    }

    /** True when this product must be left out for the client of the current request. */
    public static boolean hiddenFromClient(Product product) {
        return is(product) && !clientKnows();
    }

    /** No cart, checkout or order for a product without a price, whatever the client. */
    public static void requireForSale(Product product) {
        if (is(product)) {
            throw new ConflictException(NOT_FOR_SALE_MESSAGE);
        }
    }
}
