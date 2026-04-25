package com.learn.catalog.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Represents a single product variant — a specific combination of attributes
 * (e.g., color + size + material) that results in a distinct purchasable item.
 *
 * <p><strong>Embedded document:</strong> This class has NO {@code @Document} annotation.
 * MongoDB stores Variant objects as nested subdocuments within the parent
 * {@link Product} document's {@code variants} array. There is no separate
 * "variants" collection — everything lives in one product document.
 *
 * <p>Advantages of embedding over referencing:
 * <ul>
 *   <li>Single read fetches the full product + all variants (no joins)</li>
 *   <li>Atomic writes — updating a product and its variants happens in one operation</li>
 *   <li>Simpler queries for storefront use cases</li>
 * </ul>
 *
 * <p>Example variant for a t-shirt:
 * <pre>
 *   variantSku     = "TSHIRT-RED-M"
 *   color          = "Red"
 *   size           = "M"
 *   price          = 499.00
 *   stockQuantity  = 120
 * </pre>
 *
 * <p>Lombok annotations:
 * <ul>
 *   <li>{@code @Data} — generates getters, setters, equals, hashCode, toString</li>
 *   <li>{@code @Builder} — enables the fluent builder pattern: {@code Variant.builder().color("Red").build()}</li>
 *   <li>{@code @NoArgsConstructor} — required by Spring Data / Jackson for deserialization</li>
 *   <li>{@code @AllArgsConstructor} — required by {@code @Builder} when combined with {@code @NoArgsConstructor}</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Variant {

    /** Unique SKU for this specific variant. Example: "TSHIRT-RED-M" */
    private String variantSku;

    /**
     * Price for this specific variant.
     * May differ from the parent product's base price (e.g., larger sizes cost more).
     * {@link BigDecimal} avoids floating-point precision issues in monetary calculations.
     */
    private BigDecimal price;

    /**
     * Sale/discounted price for this variant.
     * Null if there is no active discount on this variant.
     */
    private BigDecimal discountedPrice;

    /** Available inventory count for this variant. */
    private Integer stockQuantity;

    /**
     * Variant-specific image URLs (e.g., showing the product in this specific color).
     * These supplement or replace the parent product's images for this variant.
     */
    private List<String> imageUrls;

    /** Color of this variant. Example: "Red", "Navy Blue", "Off White" */
    private String color;

    /** Size of this variant. Example: "S", "M", "L", "XL", "38", "42" */
    private String size;

    /**
     * Style/type of this variant within the product.
     * Example: "V-Neck", "Round-Neck", "Slim Fit", "Regular Fit"
     */
    private String type;

    /** Fabric or material. Example: "100% Cotton", "Polyester", "Linen Blend" */
    private String material;

    /** Country of manufacture for this variant. Example: "India", "Bangladesh" */
    private String country;
}
