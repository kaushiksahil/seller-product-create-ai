package com.learn.catalog.repository;

import com.learn.catalog.model.Product;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Spring Data MongoDB repository for {@link Product} documents.
 *
 * <p><strong>How Spring Data works here:</strong>
 * You define an interface — Spring Data generates the implementation at startup.
 * No implementation class is needed. Spring inspects method names and translates
 * them to MongoDB queries automatically (this is called "derived queries").
 *
 * <p><strong>Inherited from {@link MongoRepository}:</strong>
 * <ul>
 *   <li>{@code save(Product)} — insert if new (no id), update if existing (id present)</li>
 *   <li>{@code findById(String id)} — returns {@code Optional<Product>}</li>
 *   <li>{@code findAll()} — all products (careful — use pagination in production)</li>
 *   <li>{@code deleteById(String id)} — removes the document by _id</li>
 *   <li>{@code count()} — total number of product documents</li>
 *   <li>{@code existsById(String id)} — check if a product exists</li>
 * </ul>
 */
@Repository
public interface ProductRepository extends MongoRepository<Product, String> {

    /**
     * Find all products belonging to a specific seller.
     *
     * <p>Spring Data translates the method name {@code findBySellerId} into
     * the MongoDB query: {@code db.products.find({ "sellerId": "<sellerId>" })}
     *
     * <p>Use case: seller dashboard — "show me my products".
     *
     * @param sellerId the seller's unique identifier
     * @return all products owned by this seller; empty list if none found
     */
    List<Product> findBySellerId(String sellerId);

    /**
     * Find products matching both a category AND a status.
     *
     * <p>Spring Data translates {@code findByCategoryAndStatus} into:
     * {@code db.products.find({ "category": "<category>", "status": "<status>" })}
     *
     * <p>Use case: storefront category page — "show PUBLISHED products in CLOTHING".
     *
     * @param category the product category (e.g., "CLOTHING", "KITCHEN")
     * @param status   the product status (e.g., "PUBLISHED", "HIDDEN")
     * @return matching products; empty list if none found
     */
    List<Product> findByCategoryAndStatus(String category, String status);
}
