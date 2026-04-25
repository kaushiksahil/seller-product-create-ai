package com.learn.catalog.service;

import java.math.BigDecimal;
import java.util.List;

/**
 * Immutable value object representing a similar product retrieved from Elasticsearch.
 *
 * <p>This is a data carrier used internally by {@link HybridSearchService} and
 * {@link AiSuggestionService}. It holds only the fields useful for building
 * the LLM prompt context — not the full {@link com.learn.catalog.model.Product}.
 *
 * <p>Java Records (Java 16+) are perfect for this: immutable, concise, auto-generated
 * equals/hashCode/toString, and no boilerplate. Think of them as named tuples.
 *
 * <p>Fields map to flattened Elasticsearch source fields from
 * {@link com.learn.catalog.model.ProductDocument}:
 * <ul>
 *   <li>{@code productId} — document _id (= MongoDB product id)</li>
 *   <li>{@code variantColors/Sizes/Materials} — pre-flattened arrays from variants</li>
 * </ul>
 */
public record SimilarProduct(
        String productId,
        String productName,
        String category,
        String subCategory,
        String shortDescription,
        String longDescription,
        BigDecimal price,
        List<String> colors,
        List<String> sizes,
        List<String> materials
) {}
