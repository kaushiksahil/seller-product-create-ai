package com.learn.catalog.controller;

import com.learn.catalog.dto.ProductRequest;
import com.learn.catalog.model.Product;
import com.learn.catalog.service.ProductService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * REST controller for the product save flow.
 *
 * <p>This is the second endpoint group sellers use (after /api/ai/suggest):
 * <ol>
 *   <li>Seller calls {@code POST /api/ai/suggest} one or more times to auto-fill fields.</li>
 *   <li>Seller reviews/edits in UI.</li>
 *   <li>Seller calls {@code POST /api/products} to persist the final product.</li>
 * </ol>
 *
 * <p>All endpoints delegate immediately to {@link ProductService}.
 * Error handling (404, 400, 500) is handled globally by
 * {@link com.learn.catalog.exception.GlobalExceptionHandler}.
 *
 * <p><strong>Endpoints:</strong>
 * <pre>
 *   POST   /api/products          → create product     (201 Created)
 *   PUT    /api/products/{id}     → update product     (200 OK)
 *   GET    /api/products/{id}     → get by id          (200 OK or 404)
 *   GET    /api/products?sellerId → list seller's      (200 OK)
 *   DELETE /api/products/{id}     → soft delete        (204 No Content)
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    // ─── Create ───────────────────────────────────────────────────────────────

    /**
     * Creates a new product in MongoDB and indexes it in Elasticsearch.
     *
     * <p>{@code @Valid} triggers bean validation on {@link ProductRequest}.
     * The request body does not have required fields (all optional) since sellers
     * can save partial drafts — but the service will handle missing-field defaults.
     *
     * <p>Returns HTTP 201 Created (not 200 OK) to semantically indicate
     * that a new resource was created at a new location.
     *
     * <p>Example request body:
     * <pre>
     * {
     *   "sellerId":        "seller_001",
     *   "productName":     "Blue Cotton Kurta",
     *   "sku":             "BCK-001",
     *   "price":           499.00,
     *   "category":        "CLOTHING",
     *   "subCategory":     "Kurtas",
     *   "shortDescription":"Comfortable everyday cotton kurta",
     *   "status":          "HIDDEN"
     * }
     * </pre>
     */
    @PostMapping
    public ResponseEntity<Product> createProduct(
            @Valid @RequestBody ProductRequest request) {

        log.info("POST /api/products — seller='{}'", request.getSellerId());
        Product created = productService.createProduct(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    // ─── Update ───────────────────────────────────────────────────────────────

    /**
     * Patches an existing product with non-null fields from the request body.
     *
     * <p>Null fields in the body are ignored — only provided fields are updated.
     * This supports partial updates: a seller can update just the price without
     * re-sending the entire product.
     *
     * <p>If embedding-relevant fields changed (name, descriptions, category, images),
     * Elasticsearch is re-synced with fresh embeddings. Otherwise the ES doc is
     * left unchanged (cost optimization).
     *
     * <p>Example: update only the status to PUBLISHED:
     * <pre>
     * PUT /api/products/abc123
     * { "status": "PUBLISHED" }
     * </pre>
     */
    @PutMapping("/{id}")
    public ResponseEntity<Product> updateProduct(
            @PathVariable String id,
            @RequestBody ProductRequest request) {

        log.info("PUT /api/products/{}", id);
        Product updated = productService.updateProduct(id, request);
        return ResponseEntity.ok(updated);
    }

    // ─── Read Single ──────────────────────────────────────────────────────────

    /**
     * Returns a single product by its MongoDB id.
     *
     * <p>Returns 404 via {@link com.learn.catalog.exception.GlobalExceptionHandler}
     * if the id does not exist.
     */
    @GetMapping("/{id}")
    public ResponseEntity<Product> getProduct(@PathVariable String id) {
        log.info("GET /api/products/{}", id);
        return ResponseEntity.ok(productService.getProduct(id));
    }

    // ─── List ─────────────────────────────────────────────────────────────────

    /**
     * Returns all products belonging to a seller.
     *
     * <p>Query parameter {@code sellerId} is required for this endpoint.
     * Example: {@code GET /api/products?sellerId=seller_001}
     *
     * <p>Returns an empty list (not 404) if the seller has no products.
     */
    @GetMapping
    public ResponseEntity<List<Product>> listProducts(
            @RequestParam String sellerId) {

        log.info("GET /api/products?sellerId={}", sellerId);
        return ResponseEntity.ok(productService.listProducts(sellerId));
    }

    // ─── Delete (soft) ────────────────────────────────────────────────────────

    /**
     * Soft-deletes a product: sets status to {@code "HIDDEN"} in MongoDB
     * and removes it from the Elasticsearch index.
     *
     * <p>The product data is preserved in MongoDB for audit/history purposes.
     * It just becomes invisible to buyers and AI suggestions.
     *
     * <p>Returns HTTP 204 No Content — standard for successful DELETE
     * operations that have no response body.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteProduct(@PathVariable String id) {
        log.info("DELETE /api/products/{}", id);
        productService.deleteProduct(id);
        return ResponseEntity.noContent().build();
    }
}
