package com.learn.catalog.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

import java.util.List;

/**
 * Elasticsearch index document — a search-optimized projection of {@link Product}.
 *
 * <p><strong>Why a separate document?</strong>
 * MongoDB is the source of truth for full product data. Elasticsearch is a secondary
 * store optimized for fast full-text search, keyword filtering, faceting, and vector
 * similarity (k-NN). This document contains only the fields needed for those operations.
 * A service layer (not in scope here) keeps the two stores in sync.
 *
 * <p><strong>Index name:</strong> {@code products} — same logical name as the MongoDB
 * collection, but they are independent stores.
 *
 * <p><strong>IMPORTANT — {@code createIndex = false}:</strong>
 * Spring Data Elasticsearch would auto-create the index on first {@code save()} using
 * annotation-derived mappings. However, the auto-created mapping for {@code dense_vector}
 * fields omits the critical {@code "index": true} and {@code "similarity": "cosine"}
 * parameters — without these, Elasticsearch won't build an HNSW (approximate nearest
 * neighbor) index, and k-NN queries will fail.
 * Setting {@code createIndex = false} prevents auto-creation and delegates full index
 * lifecycle control to {@link com.learn.catalog.config.ElasticsearchIndexInitializer}.
 *
 * <p><strong>Field type guide:</strong>
 * <ul>
 *   <li>{@code Text} — analyzed/tokenized; supports full-text search with stemming.
 *       Use for productName, descriptions. Cannot be used for exact-match filtering.</li>
 *   <li>{@code Keyword} — not analyzed; exact-match only. Use for IDs, categories,
 *       status codes, and facet/aggregation fields.</li>
 *   <li>{@code Double_Number} — Elasticsearch {@code double} numeric type.
 *       Supports range queries (price between X and Y).</li>
 *   <li>{@code Dense_Vector} — fixed-length float array for k-NN similarity search.
 *       Actual mapping parameters (dims, similarity, index=true) are set programmatically
 *       in {@link com.learn.catalog.config.ElasticsearchIndexInitializer}.</li>
 * </ul>
 *
 * <p><strong>Embedding dimensions:</strong> 1024.
 * Matches {@code spring.ai.openai.embedding.options.dimensions=1024} in application.yml.
 * The OpenAI text-embedding-3-small model natively outputs 1536 dims but supports
 * truncation via the {@code dimensions} API parameter (Matryoshka Representation Learning).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(indexName = "products", createIndex = false)  // createIndex=false is critical — see Javadoc above
public class ProductDocument {

    /**
     * Elasticsearch document ID.
     * Set to the MongoDB {@link Product#getId()} so both stores share the same identifier.
     * This makes cross-store lookups trivial: fetch by ID from either store.
     */
    @Id
    private String productId;

    /**
     * Product name — full-text searchable.
     * The {@code Text} type applies Elasticsearch's standard analyzer:
     * lowercasing, whitespace tokenization, and basic stemming.
     * A search for "cotton shirts" can match "Men's Cotton T-Shirt".
     */
    @Field(type = FieldType.Text)
    private String productName;

    /**
     * Product SKU — exact keyword match only.
     * Buyers and sellers look up SKUs exactly; tokenization would break this.
     */
    @Field(type = FieldType.Keyword)
    private String sku;

    /**
     * Price as a double for numeric range queries.
     * Example: find products where price is between 200 and 800.
     * {@code FieldType.Double} maps to Elasticsearch's {@code double} field type.
     */
    @Field(type = FieldType.Double)
    private Double price;

    /** Category keyword for faceted navigation and filtering. */
    @Field(type = FieldType.Keyword)
    private String category;

    /** Subcategory keyword for drill-down filtering. */
    @Field(type = FieldType.Keyword)
    private String subCategory;

    /**
     * Product status keyword.
     * Typically used to filter: only return PUBLISHED products to buyers.
     */
    @Field(type = FieldType.Keyword)
    private String status;

    /** Short description — full-text searchable for keyword queries. */
    @Field(type = FieldType.Text)
    private String shortDescription;

    /** Long description — full-text searchable. */
    @Field(type = FieldType.Text)
    private String longDescription;

    /**
     * Pre-computed concatenation of productName + shortDescription + longDescription
     * + category + variant attributes. This single field is used to generate the
     * {@code textEmbedding} vector, maximizing semantic coverage for k-NN search.
     *
     * <p>Example: "Men's Classic White T-Shirt Comfortable everyday cotton tee
     *   100% Cotton White S M L XL CLOTHING Men's T-Shirts"
     */
    @Field(type = FieldType.Text)
    private String searchableText;

    /**
     * All variant colors flattened into a keyword array.
     * Populated from {@link Variant#getColor()} across all variants.
     * Used for faceted color filtering: "Show me all Red products".
     */
    @Field(type = FieldType.Keyword)
    private List<String> variantColors;

    /**
     * All variant sizes flattened into a keyword array.
     * Populated from {@link Variant#getSize()} across all variants.
     * Used for size filtering in the storefront.
     */
    @Field(type = FieldType.Keyword)
    private List<String> variantSizes;

    /**
     * All variant materials flattened into a keyword array.
     * Populated from {@link Variant#getMaterial()} across all variants.
     */
    @Field(type = FieldType.Keyword)
    private List<String> variantMaterials;

    /**
     * Primary product image URL.
     * Stored but NOT indexed ({@code index = false}) — we never search/filter by URL,
     * but we need it returned in search results for image display.
     * This saves Elasticsearch index space for a non-searchable field.
     */
    @Field(type = FieldType.Keyword, index = false)
    private String primaryImageUrl;

    /** Seller ID — for filtering a seller's own products in the search index. */
    @Field(type = FieldType.Keyword)
    private String sellerId;

    /**
     * Text embedding vector (1024 dimensions).
     *
     * <p>Generated by calling OpenAI's text-embedding-3-small API on {@code searchableText}.
     * Used for semantic similarity search: given a user query, embed the query text
     * and find the nearest product vectors using k-NN (cosine similarity).
     *
     * <p>Why {@code float[]} instead of {@code List<Float>}?
     * Spring Data Elasticsearch 5.3.x maps {@code float[]} directly to the
     * Elasticsearch {@code dense_vector} field. It is also more memory-efficient
     * than boxing each float into a {@code Float} object.
     *
     * <p>The actual Elasticsearch mapping params (dims=1024, index=true, similarity=cosine)
     * are set programmatically in {@link com.learn.catalog.config.ElasticsearchIndexInitializer}
     * because the {@code @Field} annotation cannot express all dense_vector parameters.
     */
    @Field(type = FieldType.Dense_Vector)
    private float[] textEmbedding;

    /**
     * Image embedding vector (1024 dimensions).
     *
     * <p>Generated by a multimodal embedding model applied to the primary product image.
     * Enables visual similarity search: "find products that look like this image".
     * (Image embedding generation is out of scope for this data-layer module.)
     *
     * <p>Same technical constraints as {@code textEmbedding} above.
     */
    @Field(type = FieldType.Dense_Vector)
    private float[] imageEmbedding;
}
