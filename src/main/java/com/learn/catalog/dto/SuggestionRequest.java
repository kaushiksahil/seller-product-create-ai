package com.learn.catalog.dto;

import com.learn.catalog.model.PricingTier;
import com.learn.catalog.model.Variant;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * Request body for the AI suggestion endpoint (POST /api/ai/suggest).
 *
 * <p>The seller can send as few or as many fields as they have.
 * Only {@code sellerId} is required — everything else is optional.
 *
 * <p>Design note: All fields are nullable by design. The AI service uses whatever
 * context is provided and generates the rest. More context → better suggestions.
 *
 * <p>Examples:
 * <ul>
 *   <li>Minimal: just {@code sellerId} + {@code productName} → AI fills everything else.</li>
 *   <li>Rich: name + category + image URL → AI fills descriptions, price, variants.</li>
 *   <li>Targeted: provide 3 fields, ask for only 2 specific output fields.</li>
 * </ul>
 */
@Data
public class SuggestionRequest {

    /**
     * Seller's unique identifier. Required for audit/scoping.
     * Annotated with @NotBlank so the controller will reject requests that omit it.
     */
    @NotBlank(message = "sellerId is required")
    private String sellerId;

    /** Product display name. Example: "Blue Cotton Kurta" */
    private String productName;

    /**
     * Top-level category. Valid values: CLOTHING, KITCHEN, ACCESSORIES.
     * If provided, the AI uses this as a hard constraint (no hallucinated categories).
     */
    private String category;

    /** Subcategory. Example: "Kurtas", "Pressure Cookers" */
    private String subCategory;

    /** Short product description (1-3 sentences). */
    private String shortDescription;

    /** Long product description with full specifications. */
    private String longDescription;

    /**
     * Product image URLs (CDN/S3 links).
     * Only the first URL is used for GPT-4o Vision description and embedding.
     * Accepts an array so the payload shape matches ProductRequest.productImages.
     */
    private List<String> imageUrl;

    /** Base retail price. Helps AI suggest realistic prices for similar products. */
    private BigDecimal price;

    /** Product SKU. If provided, AI will not overwrite it. */
    private String sku;

    /** Product status. Allowed values: "Publish", "HIDDEN". If provided, AI won't overwrite. */
    private String status;

    /** Discounted price. If provided, AI won't overwrite. */
    private BigDecimal discountedPrice;

    /** Minimum order quantity for wholesale. If provided, AI won't overwrite. */
    private Integer minQuantity;

    /** Product variants. If provided (non-empty), AI won't regenerate them. */
    private List<Variant> variants;

    /** Quantity-based pricing tiers. If provided (non-empty), AI won't regenerate them. */
    private List<PricingTier> pricingTiers;

    /**
     * Which fields to fill. If null or empty, the AI fills ALL fields
     * that are not already provided in this request.
     *
     * <p>Example: ["category", "subCategory", "shortDescription"]
     * → AI returns exactly those 3 fields and nothing else.
     */
    private List<String> requestedFields;
}
