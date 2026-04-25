package com.learn.catalog.dto;

import com.learn.catalog.model.PricingTier;
import com.learn.catalog.model.Variant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Data Transfer Object for incoming product create/update requests from sellers.
 *
 * <p><strong>Why all fields are nullable (no @NotNull/@NotBlank validation):</strong>
 * In a B2B seller dashboard, sellers often save partial drafts. A seller might
 * submit only a product name and SKU first, then add pricing and images later.
 * All fields are optional — a service layer (added in a future module) will apply
 * a "patch" strategy: merge non-null fields from the request onto the existing product.
 *
 * <p><strong>Why a separate DTO instead of using {@link com.learn.catalog.model.Product} directly?</strong>
 * <ul>
 *   <li><strong>Security:</strong> Prevents mass-assignment — a malicious request
 *       cannot set {@code sellerId} to another seller's ID, or tamper with
 *       {@code createdAt}/{@code updatedAt} fields.</li>
 *   <li><strong>Decoupling:</strong> The API contract can evolve independently of the
 *       MongoDB schema. Adding an internal field to Product won't accidentally expose it.</li>
 *   <li><strong>Flexibility:</strong> Request validation rules can differ from
 *       persistence constraints (e.g., the DB requires {@code sku} but the request
 *       might auto-generate it if omitted).</li>
 * </ul>
 *
 * <p><strong>Note on sellerId:</strong>
 * Included here for learning-project simplicity.
 * In a production app this would come from the authenticated JWT token,
 * not the request body — to prevent sellers from impersonating each other.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProductRequest {

    /**
     * Seller who owns this product.
     * Learning project: caller provides it explicitly.
     * Production: extract from JWT/session — never trust the client.
     */
    private String sellerId;

    private String productName;
    private String sku;
    private BigDecimal price;
    private BigDecimal discountedPrice;
    private Integer minQuantity;

    /**
     * Product category. Expected values: CLOTHING, KITCHEN, ACCESSORIES.
     * Null means "don't change the existing category" in update scenarios.
     */
    private String category;

    private String subCategory;

    /**
     * Product status. Expected values: HIDDEN, PUBLISHED.
     * Null preserves the existing status during updates.
     */
    private String status;

    private String shortDescription;
    private String longDescription;

    /**
     * When provided, REPLACES the entire variants array.
     * (Partial variant updates — e.g., "update only the Red/M variant" — are
     * more complex and out of scope for this data-layer module.)
     */
    private List<Variant> variants;

    /**
     * When provided, REPLACES all existing pricing tiers.
     */
    private List<PricingTier> pricingTiers;

    /**
     * When provided, REPLACES the existing image list.
     * First element is treated as the primary/thumbnail image.
     */
    private List<String> productImages;
}
