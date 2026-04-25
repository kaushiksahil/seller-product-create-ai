package com.learn.catalog.dto;

import com.learn.catalog.model.PricingTier;
import com.learn.catalog.model.Variant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Data Transfer Object for outbound product responses returned to the client.
 *
 * <p>Maps from a {@link com.learn.catalog.model.Product} MongoDB document to
 * a client-safe representation. Compared to {@link ProductRequest}:
 * <ul>
 *   <li>Includes {@code id} — the MongoDB-assigned document identifier,
 *       which the client needs for subsequent update/delete calls.</li>
 *   <li>Includes {@code sellerId} — safe to expose in a read response
 *       (the client already knows who they are).</li>
 *   <li>Includes {@code createdAt} and {@code updatedAt} — audit timestamps
 *       useful for displaying "listed X days ago" or "last updated" in the UI.</li>
 * </ul>
 *
 * <p><strong>Usage pattern (future service layer):</strong>
 * <pre>
 *   Product product = productRepository.findById(id).orElseThrow();
 *
 *   ProductResponse response = ProductResponse.builder()
 *       .id(product.getId())
 *       .productName(product.getProductName())
 *       .sku(product.getSku())
 *       .price(product.getPrice())
 *       // ... map all fields ...
 *       .createdAt(product.getCreatedAt())
 *       .updatedAt(product.getUpdatedAt())
 *       .build();
 * </pre>
 *
 * <p>For larger projects, consider using MapStruct to auto-generate this mapping.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProductResponse {

    /** MongoDB-assigned document ID. Clients use this for future API calls. */
    private String id;

    private String productName;
    private String sku;
    private BigDecimal price;
    private BigDecimal discountedPrice;
    private Integer minQuantity;
    private String category;
    private String subCategory;
    private String status;
    private String shortDescription;
    private String longDescription;
    private List<Variant> variants;
    private List<PricingTier> pricingTiers;
    private List<String> productImages;

    /** Seller who owns this listing. Safe to return in read responses. */
    private String sellerId;

    /** UTC timestamp of when this product was first created in MongoDB. */
    private Instant createdAt;

    /** UTC timestamp of the most recent update to this product. */
    private Instant updatedAt;
}
