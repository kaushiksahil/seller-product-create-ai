package com.learn.catalog.service;

import com.learn.catalog.model.Product;
import com.learn.catalog.model.ProductDocument;
import com.learn.catalog.model.Variant;
import com.learn.catalog.repository.ProductSearchRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Keeps the Elasticsearch index in sync with MongoDB.
 *
 * <p><strong>Why a separate sync service?</strong>
 * MongoDB is the source of truth. Elasticsearch is a derived, search-optimised
 * copy. Every time a product is created or updated in MongoDB, this service
 * rebuilds the corresponding {@link ProductDocument} and re-indexes it in ES.
 * If ES goes down temporarily, MongoDB still has the authoritative data and we
 * can re-index later without data loss.
 *
 * <p><strong>Two sync modes:</strong>
 * <ul>
 *   <li>{@link #syncToElasticsearch} — full sync: regenerates text + image embeddings
 *       via OpenAI. Used on create and when embedding-relevant fields change.</li>
 *   <li>{@link #syncNonEmbeddingFields} — lightweight sync: preserves existing vectors
 *       from the current ES document, updates all other fields (status, price, sku, etc.).
 *       Used when only non-semantic fields change — avoids unnecessary OpenAI API cost.</li>
 * </ul>
 *
 * <p><strong>Image embedding strategy (see {@link EmbeddingService}):</strong>
 * Only the <em>primary</em> image (first in the list) is embedded, via the
 * GPT-4o vision → description → text-embed trick. This is intentional:
 * embedding all images would multiply API cost with marginal recall gain.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductSyncService {

    private final ProductSearchRepository productSearchRepository;
    private final EmbeddingService embeddingService;
    private final HybridSearchService hybridSearchService;

    // ─── Full Sync (with embedding regeneration) ──────────────────────────────

    /**
     * Builds a {@link ProductDocument} from a saved {@link Product}, generates
     * fresh text and image embeddings, and indexes the document in Elasticsearch.
     *
     * <p>Called after every MongoDB save in {@link ProductService} when
     * embedding-relevant fields (name, descriptions, category, images) changed.
     *
     * @param product the fully-saved MongoDB product (must have a non-null id)
     */
    public void syncToElasticsearch(Product product) {
        log.debug("Full sync — regenerating embeddings for product '{}'", product.getId());

        String primaryImageUrl = getPrimaryImageUrl(product);
        String searchableText  = buildSearchableText(product);

        // Generate fresh embeddings
        float[] textEmbedding = null;
        if (StringUtils.hasText(searchableText)) {
            log.debug("Generating text embedding for product '{}'", product.getId());
            textEmbedding = embeddingService.generateTextEmbedding(searchableText);
        }

        float[] imageEmbedding = null;
        if (StringUtils.hasText(primaryImageUrl)) {
            log.debug("Generating image embedding for product '{}'", product.getId());
            imageEmbedding = embeddingService.generateImageEmbedding(primaryImageUrl, "");
        }

        buildAndSave(product, searchableText, textEmbedding, imageEmbedding);

        log.info("Full sync done for product '{}' (textEmbedding={}, imageEmbedding={})",
            product.getId(),
            textEmbedding  != null ? "set" : "null",
            imageEmbedding != null ? "set" : "null");
    }

    // ─── Lightweight Sync (reuse existing embeddings) ─────────────────────────

    /**
     * Updates non-embedding fields in Elasticsearch (status, price, sku, variants,
     * etc.) while preserving the existing vector embeddings already stored in ES.
     *
     * <p>Called when only non-semantic fields changed — avoids paying for
     * OpenAI embedding regeneration when the product's meaning hasn't changed.
     *
     * <p>If no ES document exists yet for this product (e.g., first-time sync
     * after an earlier failure), embeddings will be null in the saved doc.
     * A subsequent full sync can correct this.
     *
     * @param product the updated MongoDB product
     */
    public void syncNonEmbeddingFields(Product product) {
        log.debug("Lightweight sync — reusing existing embeddings for product '{}'", product.getId());

        // Read existing embeddings from ES so we don't lose them
        float[] textEmbedding  = null;
        float[] imageEmbedding = null;

        productSearchRepository.findById(product.getId()).ifPresent(existing -> {
            // embeddings are preserved in the closure via the local variables below
        });

        // ifPresent can't assign to local vars directly — use a holder
        var existing = productSearchRepository.findById(product.getId());
        if (existing.isPresent()) {
            textEmbedding  = existing.get().getTextEmbedding();
            imageEmbedding = existing.get().getImageEmbedding();
            log.debug("Preserved existing embeddings for product '{}'", product.getId());
        } else {
            log.warn("No ES document found for product '{}' during lightweight sync — " +
                     "embeddings will be null. Run a full re-sync to populate them.", product.getId());
        }

        String searchableText = buildSearchableText(product);
        buildAndSave(product, searchableText, textEmbedding, imageEmbedding);

        log.info("Lightweight sync done for product '{}' (embeddings preserved={})",
            product.getId(), existing.isPresent());
    }

    // ─── Delete from Elasticsearch ────────────────────────────────────────────

    /**
     * Removes a product document from the Elasticsearch index by its ID.
     *
     * <p>Called when a product is soft-deleted in MongoDB so it no longer appears
     * in AI-driven similarity searches or storefront queries.
     *
     * @param productId the MongoDB product id (= Elasticsearch document _id)
     */
    public void deleteFromElasticsearch(String productId) {
        productSearchRepository.deleteById(productId);
        log.info("Removed product '{}' from Elasticsearch index", productId);
    }

    // ─── Shared Document Builder ──────────────────────────────────────────────

    /**
     * Assembles a {@link ProductDocument} from the product and provided embeddings,
     * then persists it to Elasticsearch. Used by both sync modes.
     */
    private void buildAndSave(Product product, String searchableText,
                               float[] textEmbedding, float[] imageEmbedding) {

        List<Variant> variants = product.getVariants() != null
            ? product.getVariants() : Collections.emptyList();

        List<String> variantColors    = extractVariantField(variants, Variant::getColor);
        List<String> variantSizes     = extractVariantField(variants, Variant::getSize);
        List<String> variantMaterials = extractVariantField(variants, Variant::getMaterial);
        float[] normalizedVec = hybridSearchService.normalizeVector(imageEmbedding);
        String primaryImageUrl = getPrimaryImageUrl(product);

        ProductDocument doc = ProductDocument.builder()
            .productId(product.getId())
            .productName(product.getProductName())
            .sku(product.getSku())
            .price(product.getPrice() != null ? product.getPrice().doubleValue() : null)
            .category(product.getCategory())
            .subCategory(product.getSubCategory())
            .status(product.getStatus())
            .shortDescription(product.getShortDescription())
            .longDescription(product.getLongDescription())
            .searchableText(searchableText)
            .variantColors(variantColors)
            .variantSizes(variantSizes)
            .variantMaterials(variantMaterials)
            .primaryImageUrl(primaryImageUrl)
            .sellerId(product.getSellerId())
            .textEmbedding(textEmbedding)
            .imageEmbedding(normalizedVec)
            .build();

        productSearchRepository.save(doc);
    }

    // ─── Private Utilities ────────────────────────────────────────────────────

    /**
     * Returns the first image URL from the product's image list, or null if empty.
     * Convention: first element is the thumbnail / primary image.
     */
    private String getPrimaryImageUrl(Product product) {
        return (product.getProductImages() != null && !product.getProductImages().isEmpty())
            ? product.getProductImages().get(0)
            : null;
    }

    /**
     * Concatenates name, descriptions, category, and subcategory into a single
     * string for text embedding. More fields → richer semantic representation.
     */
    private String buildSearchableText(Product product) {
        return Stream.of(
                product.getProductName(),
                product.getShortDescription(),
                product.getLongDescription(),
                product.getCategory(),
                product.getSubCategory()
            )
            .filter(StringUtils::hasText)
            .collect(Collectors.joining(" "));
    }

    /**
     * Extracts a single string attribute from each variant, deduplicates,
     * and returns a sorted list.
     *
     * <p>Example: variants = [Red/M, Red/L, Blue/M] → colors = ["Blue", "Red"]
     */
    private List<String> extractVariantField(
            List<Variant> variants,
            java.util.function.Function<Variant, String> extractor) {
        return variants.stream()
            .map(extractor)
            .filter(Objects::nonNull)
            .filter(s -> !s.isBlank())
            .distinct()
            .sorted()
            .collect(Collectors.toList());
    }
}
