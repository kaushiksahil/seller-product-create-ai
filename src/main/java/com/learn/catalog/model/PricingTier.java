package com.learn.catalog.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Represents a quantity-based pricing tier embedded within a {@link Product} document.
 *
 * <p><strong>B2B context:</strong> Wholesale/B2B catalogs commonly use tiered pricing
 * to incentivize bulk purchases. The more units a buyer orders, the lower the per-unit cost.
 *
 * <p>Example pricing tiers for a product with base price ₹500:
 * <pre>
 *   Tier 1:  1 –  9 units → ₹500/unit  (no discount — retail price)
 *   Tier 2: 10 – 49 units → ₹450/unit  (savings = ₹50/unit)
 *   Tier 3: 50+     units → ₹400/unit  (savings = ₹100/unit)
 * </pre>
 *
 * <p>Like {@link Variant}, this is an <strong>embedded subdocument</strong> stored
 * as an array within the parent {@link Product} MongoDB document.
 *
 * <p>The {@code savings} field is pre-computed and stored to avoid recalculating
 * it on every frontend render. It equals {@code basePrice - pricePerUnit}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PricingTier {

    /**
     * Minimum quantity to qualify for this tier (inclusive).
     * Example: 10 means "order at least 10 units to get this price".
     */
    private Integer minQty;

    /**
     * Maximum quantity for this tier (inclusive).
     * For the highest tier ("50 and above"), set this to null or Integer.MAX_VALUE.
     */
    private Integer maxQty;

    /**
     * Price charged per unit when the order quantity falls within [minQty, maxQty].
     * Always less than or equal to the parent product's base price.
     */
    private BigDecimal pricePerUnit;

    /**
     * Savings per unit compared to the base product price.
     * Formula: {@code product.price - pricePerUnit}
     * Pre-computed and stored for fast UI rendering without extra arithmetic.
     */
    private BigDecimal savings;
}
