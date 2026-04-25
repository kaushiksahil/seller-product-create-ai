package com.learn.catalog.repository;

import com.learn.catalog.model.ProductDocument;
import org.springframework.data.elasticsearch.repository.ElasticsearchRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data Elasticsearch repository for {@link ProductDocument} index documents.
 *
 * <p><strong>How it works:</strong> Same Spring Data magic as {@link ProductRepository} —
 * define the interface, Spring generates the implementation. The difference is that
 * queries go to Elasticsearch instead of MongoDB.
 *
 * <p><strong>Inherited from {@link ElasticsearchRepository}:</strong>
 * <ul>
 *   <li>{@code save(ProductDocument)} — index a document (create or replace by ID)</li>
 *   <li>{@code findById(String id)} — retrieve a document by its Elasticsearch _id</li>
 *   <li>{@code deleteById(String id)} — remove a document from the index</li>
 *   <li>{@code findAll()} — retrieve all documents (use with caution — no pagination)</li>
 *   <li>{@code saveAll(Iterable)} — bulk index multiple documents at once</li>
 * </ul>
 *
 * <p><strong>For k-NN / vector similarity search:</strong>
 * The repository's derived-query mechanism does not support k-NN queries.
 * Those require using {@code ElasticsearchOperations} directly with a
 * {@code KnnQuery} in a service class. That will be added in a future module.
 *
 * <p><strong>Index lifecycle:</strong>
 * The "products" index is created/managed by
 * {@link com.learn.catalog.config.ElasticsearchIndexInitializer} — NOT by this repository.
 * ({@code @Document(createIndex = false)} on ProductDocument enforces this.)
 */
@Repository
public interface ProductSearchRepository extends ElasticsearchRepository<ProductDocument, String> {

    // Derived query examples you can uncomment and use later:

    // Find all documents for a given category (e.g., "CLOTHING")
    // List<ProductDocument> findByCategory(String category);

    // Find published products in a category for storefront display
    // List<ProductDocument> findByCategoryAndStatus(String category, String status);

    // Full-text search on productName (uses the Text field's analyzer)
    // Page<ProductDocument> findByProductNameContaining(String keyword, Pageable pageable);

    // Filter by seller (useful for seller-scoped search features)
    // List<ProductDocument> findBySellerId(String sellerId);
}
