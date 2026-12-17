package com.omnia.backend.dto.response;

import lombok.*;

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrderItemResponse {

    private Long productId;

    private String productName;

    private String productImage;

    /** Size bought (null when unsized or deleted since); variantInfo keeps the text, e.g. "Masa: M". */
    private Long variantId;

    private String variantInfo;

    private BigDecimal unitPrice;

    /** Lek-priced product: the Lek unit price the buyer saw when ordering; null for a euro-priced one. */
    private BigDecimal unitPriceLek;

    private Integer quantity;

    private BigDecimal subtotal;
}