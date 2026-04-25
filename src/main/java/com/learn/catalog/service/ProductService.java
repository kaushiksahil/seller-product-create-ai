package com.learn.catalog.service;

import com.learn.catalog.dto.ProductRequest;
import com.learn.catalog.exception.NotFoundException;
import com.learn.catalog.model.Product;
import com.learn.catalog.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Core business logic for product lifecycle management.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>CRUD operations on MongoDB via {@link ProductRepository}</li>
 *   <li>Keeping Elasticsearch in sync via {@link ProductSyncService}</li>
 *   <li>Smart re-embedding: only regenerate vectors when relevant fields change</li>
 * </ul>
 *
 * <p><strong>Sync strategy (synchronous for learning clarity):</strong>
 * Both MongoDB and Elasticsearch writes happen in the same request thread.
 * The seller gets a success response only after both stores confirm the write.
 * This means latency is higher (two DB calls + two OpenAI API calls for embeddings),
 * but the behaviour is simple to understand and debug.
 *
 * <p>In a production system, you might publish a Kafka event after the MongoDB
 * write and let a separate consumer handle the ES sync asynchronously.
 * That decouples latency from the seller's request, but adds operational complexity.
 *
 * <p><strong>Soft delete:</strong>
 * Products are never hard-deleted from MongoDB — status is set to {@code "HIDDEN"}.
 * This preserves order history and audit trails. However, the product IS removed
 * from Elasticsearch so it no longer surfaces in searches or AI suggestions.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository    productRepository;
    private final ProductSyncService   productSyncService;

    // ─── Create ───────────────────────────────────────────────────────────────

    /**
     * Creates a new product in MongoDB and indexes it in Elasticsearch.
     *
     * <p>Mapping from {@link ProductRequest} to {@link Product} is done manually
     * here. For a larger project, consider MapStruct for automatic mapping.
     *
     * @param request the seller's product data (all fields optional except sellerId)
     * @return the saved product with its MongoDB-assigned id and audit timestamps
     */
    public Product createProduct(ProductRequest request) {
        log.info("Creating product '{}' for seller '{}'",
            request.getProductName(), request.getSellerId());

        // ── Map request → entity ─────────────────────────────────────────────
        // @Builder.Default on Product.status means the default "HIDDEN" is used
        // if request.getStatus() is null. We override it explicitly here for clarity.
        Product product = Product.builder()
            .productName(request.getProductName())
            .sku(request.getSku())
            .price(request.getPrice())
            .discountedPrice(request.getDiscountedPrice())
            .minQuantity(request.getMinQuantity())
            .category(request.getCategory())
            .subCategory(request.getSubCategory())
            .status(request.getStatus() != null ? request.getStatus() : "HIDDEN")
            .shortDescription(request.getShortDescription())
            .longDescription(request.getLongDescription())
            .variants(request.getVariants())
            .pricingTiers(request.getPricingTiers())
            .productImages(request.getProductImages())
            .sellerId(request.getSellerId())
            // Note: @CreatedDate/@LastModifiedDate on Product would auto-set these
            // via MongoDB auditing. Setting them explicitly here too, for transparency.
            .createdAt(Instant.now())
            .updatedAt(Instant.now())
            .build();

        // ── Save to MongoDB ───────────────────────────────────────────────────
        // save() performs an upsert. Since id is null here, MongoDB generates
        // a new ObjectId and populates product.id after the call.
        Product saved = productRepository.save(product);
        log.debug("Saved product '{}' to MongoDB", saved.getId());

        // ── Sync to Elasticsearch (with embeddings) ───────────────────────────
        // This call generates embeddings via OpenAI and indexes the document.
        // Runs synchronously — seller waits for both writes to complete.
        productSyncService.syncToElasticsearch(saved);

        return saved;
    }

    // ─── Update ───────────────────────────────────────────────────────────────

    /**
     * Patches an existing product with non-null fields from the request.
     *
     * <p><strong>Patch semantics:</strong> Only fields present (non-null) in the
     * request are applied. Null fields mean "keep existing value". This allows
     * sellers to update just the price without re-sending the whole product.
     *
     * <p><strong>Smart re-embedding:</strong>
     * Regenerating embeddings costs money (OpenAI API) and adds latency.
     * We only re-embed if fields that affect the embedding actually changed:
     * productName, descriptions, category, subCategory, or the primary image.
     * A price-only update skips the embedding step entirely.
     *
     * @param id      the MongoDB product id
     * @param request fields to update (null = keep existing)
     * @return the updated product
     * @throws NotFoundException if no product with this id exists
     */
    public Product updateProduct(String id, ProductRequest request) {
        log.info("Updating product '{}'", id);

        // ── Load existing ────────────────────────────────────────────────────
        Product existing = productRepository.findById(id)
            .orElseThrow(() -> new NotFoundException("Product not found: " + id));

        // ── Detect if embedding-relevant fields are changing ─────────────────
        // Check BEFORE applying updates so we compare old vs new values.
        boolean needsReEmbedding = embeddingFieldsChanged(request, existing);
        log.debug("Product '{}' needsReEmbedding={}", id, needsReEmbedding);

        // ── Apply non-null fields from request (patch strategy) ──────────────
        if (request.getProductName()      != null) existing.setProductName(request.getProductName());
        if (request.getSku()              != null) existing.setSku(request.getSku());
        if (request.getPrice()            != null) existing.setPrice(request.getPrice());
        if (request.getDiscountedPrice()  != null) existing.setDiscountedPrice(request.getDiscountedPrice());
        if (request.getMinQuantity()      != null) existing.setMinQuantity(request.getMinQuantity());
        if (request.getCategory()         != null) existing.setCategory(request.getCategory());
        if (request.getSubCategory()      != null) existing.setSubCategory(request.getSubCategory());
        if (request.getStatus()           != null) existing.setStatus(request.getStatus());
        if (request.getShortDescription() != null) existing.setShortDescription(request.getShortDescription());
        if (request.getLongDescription()  != null) existing.setLongDescription(request.getLongDescription());
        if (request.getVariants()         != null) existing.setVariants(request.getVariants());
        if (request.getPricingTiers()     != null) existing.setPricingTiers(request.getPricingTiers());
        if (request.getProductImages()    != null) existing.setProductImages(request.getProductImages());

        // @LastModifiedDate auditing will also set this, but explicit for clarity
        existing.setUpdatedAt(Instant.now());

        // ── Save to MongoDB ───────────────────────────────────────────────────
        Product updated = productRepository.save(existing);

        // ── Conditionally re-sync to Elasticsearch ───────────────────────────
        // Always sync so non-embedding field changes (status, price, sku, variants)
        // are reflected in ES. The difference is whether embeddings are regenerated.
        if (needsReEmbedding) {
            log.info("Embedding-relevant fields changed — full re-sync for product '{}'", id);
            productSyncService.syncToElasticsearch(updated);
        } else {
            log.info("Non-embedding fields changed — lightweight sync for product '{}'", id);
            productSyncService.syncNonEmbeddingFields(updated);
        }

        return updated;
    }

    // ─── Read ─────────────────────────────────────────────────────────────────

    /**
     * Returns all products belonging to a seller.
     *
     * @param sellerId the seller's unique identifier
     * @return all products for this seller (empty list if none)
     */
    public List<Product> listProducts(String sellerId) {
        return productRepository.findBySellerId(sellerId);
    }

    /**
     * Returns a single product by its MongoDB id.
     *
     * @param id the product id
     * @return the product
     * @throws NotFoundException if no product with this id exists
     */
    public Product getProduct(String id) {
        return productRepository.findById(id)
            .orElseThrow(() -> new NotFoundException("Product not found: " + id));
    }

    // ─── Delete (soft) ────────────────────────────────────────────────────────

    /**
     * Soft-deletes a product by setting its status to {@code "HIDDEN"}.
     *
     * <p><strong>Why not hard-delete?</strong>
     * Preserves order history, analytics data, and audit trails.
     * MongoDB is the permanent record. We only remove from Elasticsearch
     * so the product no longer appears in buyer searches or AI suggestions.
     *
     * @param id the product id
     * @throws NotFoundException if no product with this id exists
     */
    public void deleteProduct(String id) {
        Product product = productRepository.findById(id)
            .orElseThrow(() -> new NotFoundException("Product not found: " + id));

        // Soft delete in MongoDB — just flip the status
        product.setStatus("HIDDEN");
        product.setUpdatedAt(Instant.now());
        productRepository.save(product);
        log.info("Soft-deleted product '{}' in MongoDB (status=HIDDEN)", id);

        // Hard delete from Elasticsearch — removes from all searches immediately
        productSyncService.deleteFromElasticsearch(id);
    }

    // ─── Private Helpers ─────────────────────────────────────────────────────

    /**
     * Determines whether any field that contributes to the product's embedding
     * has changed in this update request.
     *
     * <p>Embedding-relevant fields:
     * <ul>
     *   <li>{@code productName} — primary semantic signal</li>
     *   <li>{@code shortDescription}, {@code longDescription} — rich text content</li>
     *   <li>{@code category}, {@code subCategory} — taxonomy</li>
     *   <li>{@code productImages[0]} — primary image (used for image embedding)</li>
     * </ul>
     *
     * @param request  the update request (non-null fields = requested changes)
     * @param existing the current product state in MongoDB
     * @return {@code true} if any embedding-relevant field is being changed
     */
    private boolean embeddingFieldsChanged(ProductRequest request, Product existing) {
        return hasChanged(request.getProductName(),       existing.getProductName())
            || hasChanged(request.getShortDescription(),  existing.getShortDescription())
            || hasChanged(request.getLongDescription(),   existing.getLongDescription())
            || hasChanged(request.getCategory(),          existing.getCategory())
            || hasChanged(request.getSubCategory(),       existing.getSubCategory())
            || primaryImageChanged(request.getProductImages(), existing.getProductImages());
    }

    /**
     * Returns true if {@code newValue} is non-null and differs from {@code existingValue}.
     * A null {@code newValue} means "no change requested" — returns false.
     */
    private boolean hasChanged(String newValue, String existingValue) {
        return newValue != null && !Objects.equals(newValue, existingValue);
    }

    /**
     * Returns true if the new image list is non-null and has a different primary image
     * (first element) compared to the existing list.
     */
    private boolean primaryImageChanged(List<String> newImages, List<String> existingImages) {
        if (newImages == null) return false; // No image change in this request
        String newPrimary      = newImages.isEmpty()      ? null : newImages.get(0);
        String existingPrimary = existingImages == null || existingImages.isEmpty()
                                 ? null : existingImages.get(0);
        return !Objects.equals(newPrimary, existingPrimary);
    }
}
