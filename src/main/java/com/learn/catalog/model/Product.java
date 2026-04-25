package com.learn.catalog.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Primary MongoDB entity representing a product in the B2B catalog.
 *
 * <p><strong>Storage:</strong> Each Product is one BSON document in the
 * {@code products} collection. MongoDB auto-generates an {@code _id} (ObjectId)
 * which Spring Data maps to the {@code id} String field.
 *
 * <p><strong>Design choices:</strong>
 * <ul>
 *   <li>Variants and pricing tiers are <em>embedded</em> (not in a separate collection)
 *       so a single {@code findById()} returns the full product graph — no joins needed.</li>
 *   <li>{@code status} defaults to {@code "HIDDEN"} — new products are invisible to buyers
 *       until the seller explicitly publishes them. {@code @Builder.Default} is needed so
 *       Lombok's builder respects the default value.</li>
 *   <li>{@code BigDecimal} is used for all monetary fields to avoid floating-point
 *       rounding errors (never use {@code double} for prices).</li>
 *   <li>{@code Instant} (UTC) is used for timestamps — it's timezone-neutral and
 *       serialises cleanly to ISO-8601 strings in JSON.</li>
 * </ul>
 *
 * <p><strong>Auditing:</strong> {@code @CreatedDate} and {@code @LastModifiedDate}
 * are automatically populated by Spring Data MongoDB's auditing infrastructure,
 * enabled via {@code @EnableMongoAuditing} in {@link com.learn.catalog.CatalogApplication}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "products")   // Maps this class to the "products" MongoDB collection
public class Product {

    /**
     * MongoDB document ID.
     * Spring Data generates an ObjectId on first save and maps it to this field.
     * Using String (not ObjectId) for easy JSON serialization without custom converters.
     */
    @Id
    private String id;

    /** Human-readable product display name. Example: "Men's Classic White T-Shirt" */
    private String productName;

    /**
     * Parent-level Stock Keeping Unit — unique across the catalog.
     * Each variant has its own {@link Variant#getVariantSku()}.
     * Example: "TSHIRT-WHITE-001"
     */
    private String sku;

    /**
     * Base retail price before any discount.
     * BigDecimal ensures exact decimal representation (no floating-point drift).
     */
    private BigDecimal price;

    /**
     * Active sale/discounted price shown to buyers.
     * Null means no current discount — show {@code price} as the selling price.
     */
    private BigDecimal discountedPrice;

    /**
     * Minimum order quantity for B2B purchases.
     * Buyers cannot add fewer than this many units to an order.
     */
    private Integer minQuantity;

    /**
     * Top-level product category.
     * Expected values per spec: CLOTHING, KITCHEN, ACCESSORIES
     */
    private String category;

    /** Subcategory within the main category. Example: "Men's T-Shirts", "Cookware" */
    private String subCategory;

    /**
     * Product lifecycle status.
     * HIDDEN  — visible only to the seller in their dashboard (default for new products).
     * PUBLISHED — visible to buyers on the storefront.
     *
     * {@code @Builder.Default} is required because Lombok's @Builder would otherwise
     * ignore the field initializer ("HIDDEN") and set null when the builder is used.
     */
    @Builder.Default
    private String status = "HIDDEN";

    /**
     * Short product description for listing cards (1–3 sentences).
     * Used in search result snippets and category pages.
     */
    private String shortDescription;

    /**
     * Full product description for the product detail page.
     * Can include specifications, care instructions, size guides, etc.
     */
    private String longDescription;

    /**
     * Specific purchasable variants (e.g., Red/M, Blue/L).
     * Stored as an embedded subdocument array inside this document.
     * Null/empty means the product has no variants (single SKU product).
     */
    private List<Variant> variants;

    /**
     * Quantity-break pricing tiers for B2B bulk orders.
     * Empty list means flat pricing (no volume discounts).
     * See {@link PricingTier} for the tier structure.
     */
    private List<PricingTier> pricingTiers;

    /**
     * CDN/S3 URLs for product images.
     * Convention: first element is the primary/thumbnail image.
     */
    private List<String> productImages;

    /**
     * Identifier of the seller who owns this product listing.
     * Used to scope queries to a seller's own products in the dashboard.
     */
    private String sellerId;

    /**
     * UTC timestamp of document creation.
     * Set automatically by Spring Data MongoDB auditing on the first {@code save()}.
     * Never changes after initial creation.
     */
    @CreatedDate
    private Instant createdAt;

    /**
     * UTC timestamp of the most recent update.
     * Updated automatically by Spring Data MongoDB auditing on every {@code save()}.
     */
    @LastModifiedDate
    private Instant updatedAt;
}
