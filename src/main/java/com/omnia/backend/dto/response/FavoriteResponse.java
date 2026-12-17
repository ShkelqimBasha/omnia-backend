package com.omnia.backend.dto.response;

import lombok.*;

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FavoriteResponse {

    private Long id;

    private Long productId;

    private String productName;

    private String brand;

    private BigDecimal price;

    private BigDecimal discountPrice;

    /** "Na shkruani për çmimin": no price to show (price is 0.00). */
    private boolean priceOnRequest;

    /** "EUR" or "ALL"; with "ALL" priceLek / discountPriceLek are the fixed Lek amounts (else null). */
    private String priceCurrency;

    private BigDecimal priceLek;

    private BigDecimal discountPriceLek;

    private String category;

    private String status;

    private String imageUrl;
}