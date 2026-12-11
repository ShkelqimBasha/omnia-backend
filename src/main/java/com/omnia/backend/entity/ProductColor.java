package com.omnia.backend.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * A colour of a clothing or shoe product. The sizes of a product with colours
 * are {@code product_variants} rows that carry the colour's name
 * (see {@link com.omnia.backend.catalog.ProductSizes}).
 */
@Entity
@Table(name = "product_colors")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProductColor {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(name = "name", nullable = false, length = 40)
    private String name;

    /** "#rrggbb", lower-case. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.CHAR)
    @Column(name = "hex", nullable = false, length = 7)
    private String hex;

    /** The product photo that shows this colour; the database unlinks it when the photo is deleted. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "image_id")
    private ProductImage image;

    /** Display order, from 0. */
    @Column(name = "position", nullable = false)
    @Builder.Default
    private Integer position = 0;
}
