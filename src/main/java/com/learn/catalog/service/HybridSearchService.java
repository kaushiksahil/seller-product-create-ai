package com.learn.catalog.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.KnnSearch;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Service for hybrid (text + image) vector similarity search on Elasticsearch.
 *
 * <p>
 * <strong>What is kNN search?</strong> k-Nearest Neighbors (kNN) finds the
 * {@code k} documents whose embedding vectors are closest to a query vector.
 * Elasticsearch uses the HNSW algorithm for approximate nearest neighbor search
 * — fast even with millions of documents.
 *
 * <p>
 * <strong>Why native ElasticsearchClient here instead of Spring Data
 * ES?</strong>
 * {@link org.springframework.data.elasticsearch.repository.ElasticsearchRepository}
 * does not support kNN query derivation from method names. For kNN queries, we
 * must use either {@code ElasticsearchOperations} with a {@code KnnQuery} or
 * the lower-level native {@link ElasticsearchClient}. The native client gives
 * us direct access to the full Elasticsearch kNN API including
 * {@code numCandidates} and filter chaining.
 *
 * <p>
 * <strong>Hybrid search strategy:</strong>
 * <ul>
 * <li>Both embeddings available → two kNN queries (text + image), ES merges
 * scores</li>
 * <li>Text only → single kNN on {@code textEmbedding} field</li>
 * <li>Image only → single kNN on {@code imageEmbedding} field</li>
 * <li>No embeddings → skip search, return empty list (cold-start with no input
 * context)</li>
 * </ul>
 *
 * <p>
 * <strong>Cold-start safety:</strong> If the Elasticsearch index has 0
 * documents, kNN returns an empty hit list. This service returns an empty
 * {@code List} and NEVER throws exceptions — the caller
 * ({@link AiSuggestionService}) treats an empty list as "cold start" and asks
 * the LLM to generate from its own knowledge.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HybridSearchService {

	/**
	 * How many candidate vectors Elasticsearch considers during HNSW traversal
	 * before selecting the top-k final results. Higher = better recall, slightly
	 * slower. 50 is a good default.
	 */
	private static final int NUM_CANDIDATES = 1000;

	/**
	 * The native Elasticsearch Java API client (co.elastic.clients).
	 * Auto-configured by Spring Data Elasticsearch from application.yml:
	 * spring.elasticsearch.uris: http://localhost:9200
	 */
	private final ElasticsearchClient elasticsearchClient;

	// ─── Public API ──────────────────────────────────────────────────────────

	/**
	 * Finds similar products using kNN vector search on Elasticsearch.
	 *
	 * <p>
	 * Always filters for {@code status = "PUBLISHED"} so only buyer-visible
	 * products are used as references. Draft/hidden products are excluded.
	 *
	 * @param textEmbedding  1024-dim vector from the seller's text input (or null)
	 * @param imageEmbedding 1024-dim vector from the product image (or null)
	 * @param categoryFilter optional category to narrow results (e.g., "CLOTHING")
	 * @param topK           maximum number of similar products to return
	 * @return list of similar products, empty if catalog is cold or no match found
	 */
	public List<SimilarProduct> findSimilar(float[] textEmbedding, float[] imageEmbedding, String categoryFilter,
			int topK) {

		// If we have no embeddings, we can't do a meaningful kNN search.
		// Return empty — the caller will handle cold start via LLM-only generation.
		boolean hasText = textEmbedding != null && textEmbedding.length > 0;
		boolean hasImage = imageEmbedding != null && imageEmbedding.length > 0;

		if (!hasText && !hasImage) {
			log.debug("No embeddings provided — skipping ES kNN search");
			return Collections.emptyList();
		}

		try {
			// ── Build the kNN query list ─────────────────────────────────────
			List<Query> filters = buildFilters(categoryFilter);
			List<KnnSearch> knnQueries = new ArrayList<>();

			if (hasText) {
				float[] normalizedVec = normalizeVector(textEmbedding);
				knnQueries.add(buildKnn("textEmbedding", normalizedVec, topK, filters));
			}
			if (hasImage) {
				float[] normalizedVec = normalizeVector(imageEmbedding);
				checkSimilarity(normalizedVec);
				knnQueries.add(buildImageKnn("imageEmbedding", normalizedVec, topK, filters));
			}
			log.debug("Running {}-vector kNN search (topK={}, categoryFilter='{}')", knnQueries.size(), topK,
					categoryFilter);

			// ── Execute the search ───────────────────────────────────────────
			// When multiple kNN queries are provided, Elasticsearch merges their
			// scores and returns the globally top-k results across both fields.
			// Raw Map.class → Jackson deserializes document source into Map<String,Object>
			@SuppressWarnings("unchecked")
			SearchResponse<Map> response = elasticsearchClient.search(
					s -> s.index("products").knn(knnQueries).size(topK).minScore(0.75),
					(Class<Map>) (Class<?>) Map.class);

			// ── Parse hits → SimilarProduct ──────────────────────────────────
			return parseHits(response);

		} catch (Exception e) {
			// Swallow exceptions — cold-start safety.
			// If ES is down or the index is empty, we fall back to LLM-only generation.
			log.warn("ES kNN search failed (returning empty, will use cold-start LLM): {}", e.getMessage());
			return Collections.emptyList();
		}
	}

	// ─── Private Helpers ─────────────────────────────────────────────────────

	private void checkSimilarity (float[] vec) throws ElasticsearchException, IOException {
		SearchResponse<Map> response = elasticsearchClient.search(
			    s -> s
			        .index("products")
			        .query(q -> q
			            .term(t -> t
			                .field("status.keyword")
			                .value("Publish")
			            )
			        )
			        .size(100),
			    (Class<Map>) (Class<?>) Map.class
			);
			    
			    
			    List<float[]> dbEmbeddings = new ArrayList<>();

			    for (Hit<Map> hit : response.hits().hits()) {
			        Map source = hit.source();

			        List<Double> embeddingList = (List<Double>) source.get("imageEmbedding");

			        float[] embedding = new float[embeddingList.size()];
			        for (int i = 0; i < embeddingList.size(); i++) {
			            embedding[i] = embeddingList.get(i).floatValue();
			        }

			        dbEmbeddings.add(embedding);
			    }
			    for (int i = 0; i < dbEmbeddings.size(); i++) {
			        dbEmbeddings.set(i, normalizeVector(dbEmbeddings.get(i)));
			    }
			    for (float[] dbVec : dbEmbeddings) {
			        double score = cosineSimilarity(dbVec, vec);
			        System.out.println("Similarity: " + score);
			    }
	}

	private double cosineSimilarity(float[] a, float[] b) {
		double dot = 0.0;
		double normA = 0.0;
		double normB = 0.0;

		for (int i = 0; i < a.length; i++) {
			dot += a[i] * b[i];
			normA += a[i] * a[i];
			normB += b[i] * b[i];
		}

		return dot / (Math.sqrt(normA) * Math.sqrt(normB));
	}

	public float[] normalizeVector(float[] vec) {
		if (vec == null || vec.length == 0) {
			return vec;
		}
		double sum = 0.0;
		for (float v : vec) {
			sum += v * v;
		}
		double norm = Math.sqrt(sum);
		if (norm == 0.0) {
			return vec;
		}
		for (int i = 0; i < vec.length; i++) {
			vec[i] /= norm;
		}
		return vec;
	}

	/**
	 * Builds a single kNN query for a given embedding field.
	 *
	 * @param field   the Elasticsearch dense_vector field name
	 * @param vector  the query vector
	 * @param k       number of top results to return from this query
	 * @param filters pre-built term filters (status=PUBLISHED + optional category)
	 */
	private KnnSearch buildKnn(String field, float[] vector, int k, List<Query> filters) {
		List<Float> queryVec = toFloatList(vector);
		// .k() and .numCandidates() expect Long in the ES Java client 8.x
		return KnnSearch.of(knn -> knn.field(field).queryVector(queryVec).numCandidates((long) NUM_CANDIDATES)
				.k((long) k).filter(filters) // filter is applied INSIDE the kNN (before scoring)
		);
	}

	private KnnSearch buildImageKnn(String field, float[] vector, int k, List<Query> filters) {
		List<Float> queryVec = toFloatList(vector);
		// .k() and .numCandidates() expect Long in the ES Java client 8.x
		return KnnSearch.of(knn -> knn.field(field).queryVector(queryVec).numCandidates((long) NUM_CANDIDATES)
				.k((long) k).filter(filters) // filter is applied INSIDE the kNN (before scoring)
		);
	}

	/**
	 * Builds the filter queries applied within each kNN query.
	 *
	 * <p>
	 * Pre-filter strategy: filters are applied during HNSW traversal (not after),
	 * which is more efficient than post-filtering in Elasticsearch 8.x.
	 *
	 * @param categoryFilter optional category string; null/blank means no category
	 *                       filter
	 * @return list of Query objects that will be passed as kNN filters
	 */
	private List<Query> buildFilters(String categoryFilter) {
		List<Query> filters = new ArrayList<>();

		// Always restrict to PUBLISHED products — we don't want to surface
		// another seller's draft products as style references.
		filters.add(Query.of(q -> q.term(t -> t.field("status.keyword").value("Publish"))));

		// Optional category filter — narrows the semantic neighborhood to the
		// same product type (e.g., only compare Kurtas to other Kurtas).
		if (categoryFilter != null && !categoryFilter.isBlank()) {
			filters.add(Query.of(q -> q.term(t -> t.field("category").value(categoryFilter))));
		}

		return filters;
	}

	/**
	 * Parses Elasticsearch hits into {@link SimilarProduct} records.
	 *
	 * <p>
	 * The document source is a raw {@code Map<String,Object>} because we used
	 * {@code Map.class} in the search call. Field values are standard Java types
	 * (String, Double, List) as deserialized by Jackson.
	 */
	@SuppressWarnings("unchecked")
	private List<SimilarProduct> parseHits(SearchResponse<Map> response) {
		List<SimilarProduct> results = new ArrayList<>();

		for (Hit<Map> hit : response.hits().hits()) {
			Map<String, Object> src = hit.source();
			if (src == null)
				continue;

			SimilarProduct sp = new SimilarProduct(hit.id(), // _id = MongoDB product id
					(String) src.get("productName"), (String) src.get("category"), (String) src.get("subCategory"),
					(String) src.get("shortDescription"), (String) src.get("longDescription"),
					parseBigDecimal(src.get("price")), parseStringList(src.get("variantColors")),
					parseStringList(src.get("variantSizes")), parseStringList(src.get("variantMaterials")));
			results.add(sp);
		}

		log.debug("kNN search returned {} similar products", results.size());
		return results;
	}

	// ─── Type Utilities ───────────────────────────────────────────────────────

	/**
	 * Converts a primitive {@code float[]} to a {@code List<Float>} as required by
	 * the Elasticsearch Java API client's {@code queryVector()} method.
	 */
	private List<Float> toFloatList(float[] arr) {
		List<Float> list = new ArrayList<>(arr.length);
		for (float f : arr)
			list.add(f);
		return list;
	}

	/**
	 * Safely parses a BigDecimal from a raw map value (could be Double or String
	 * from ES).
	 */
	private BigDecimal parseBigDecimal(Object value) {
		if (value == null)
			return null;
		try {
			return new BigDecimal(value.toString());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/**
	 * Safely casts a raw object to List&lt;String&gt;. ES returns JSON arrays as
	 * {@code List<Object>} via Jackson; each element is already a String for
	 * Keyword fields.
	 */
	@SuppressWarnings("unchecked")
	private List<String> parseStringList(Object value) {
		if (value instanceof List<?> list) {
			// Safe cast — Keyword fields in ES contain strings
			return (List<String>) list;
		}
		return Collections.emptyList();
	}
}
