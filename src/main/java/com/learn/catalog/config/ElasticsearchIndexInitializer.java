package com.learn.catalog.config;

import com.learn.catalog.model.ProductDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.data.elasticsearch.core.document.Document;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Initializes the Elasticsearch "products" index on application startup.
 *
 * <p><strong>Why not rely on Spring Data's auto-creation?</strong>
 * Spring Data Elasticsearch can auto-create an index using {@code @Document} and
 * {@code @Field} annotations. However, it cannot express all {@code dense_vector}
 * mapping parameters through annotations in Spring Data ES 5.3.x. Specifically:
 * <ul>
 *   <li>{@code "index": true} — enables HNSW (approximate nearest neighbor) indexing.
 *       Without this, Elasticsearch stores the vector but won't do fast k-NN queries.</li>
 *   <li>{@code "similarity": "cosine"} — specifies the distance metric for k-NN search.</li>
 * </ul>
 * If the index is auto-created without these params, all vector similarity queries will fail.
 * Setting {@code createIndex = false} on {@link ProductDocument} delegates full control here.
 *
 * <p><strong>Why {@link ApplicationRunner} and not {@code @PostConstruct}?</strong>
 * {@code ApplicationRunner.run()} is called AFTER the entire Spring context is initialized
 * and all beans are wired. {@code @PostConstruct} runs during bean construction, which can
 * cause issues if other infrastructure beans (like the Elasticsearch client) aren't fully
 * ready yet. {@code ApplicationRunner} is the safe, idiomatic Spring Boot choice for
 * post-startup initialization tasks.
 *
 * <p><strong>Idempotency:</strong>
 * This initializer checks whether the index already exists before creating it.
 * Safe to restart the application multiple times — the index is only created once.
 *
 * <p><strong>Index configuration:</strong>
 * <ul>
 *   <li>1 shard — appropriate for development/small data. For production, calculate
 *       shards based on expected document count and data size.</li>
 *   <li>1 replica — provides one redundant copy. Set to 0 for single-node dev clusters
 *       (Elasticsearch marks the index "yellow" with replicas on a single node).</li>
 *   <li>dense_vector fields: 1024 dims, cosine similarity, HNSW indexing enabled.</li>
 * </ul>
 */
@Slf4j                      // Lombok: generates a 'log' SLF4J logger field
@Component                  // Registers this as a Spring bean — gets component-scanned
@RequiredArgsConstructor    // Lombok: generates a constructor for all 'final' fields (used for injection)
public class ElasticsearchIndexInitializer implements ApplicationRunner {

    /**
     * Number of embedding dimensions.
     *
     * <p>This constant MUST match:
     * <ol>
     *   <li>{@code spring.ai.openai.embedding.options.dimensions} in application.yml</li>
     *   <li>The {@code "dims"} value in {@link #buildDenseVectorMapping()}</li>
     * </ol>
     * If these get out of sync, Elasticsearch will reject embedding vectors at index time.
     */
    private static final int EMBEDDING_DIMS = 1024;

    /**
     * Elasticsearch index name.
     * Must match {@code @Document(indexName = "products")} on {@link ProductDocument}.
     */
    private static final String INDEX_NAME = "products";

    /**
     * Spring Data Elasticsearch's high-level operations API.
     * Auto-configured by Spring Boot when {@code spring-boot-starter-data-elasticsearch}
     * is on the classpath and {@code spring.elasticsearch.uris} is set.
     *
     * <p>Used here to interact with the Elasticsearch Index API (create, check existence,
     * put mappings). It's more idiomatic than using the low-level REST client directly.
     */
    private final ElasticsearchOperations elasticsearchOperations;

    /**
     * Runs after the Spring application context is fully initialized.
     *
     * <p>Strategy:
     * <ol>
     *   <li>Get an {@link IndexOperations} handle scoped to {@link ProductDocument}.</li>
     *   <li>If the index already exists → log and exit (idempotent).</li>
     *   <li>If not → create the index with settings, then apply mappings.</li>
     * </ol>
     *
     * @param args command-line arguments (not used here)
     */
    @Override
    public void run(ApplicationArguments args) {
        log.info("=== Elasticsearch Index Initializer ===");
        log.info("Checking if index '{}' exists...", INDEX_NAME);

        // IndexOperations provides all index-level operations: create, delete, exists, putMapping, etc.
        // Scoping to ProductDocument.class lets Spring Data derive the index name automatically.
        IndexOperations indexOps = elasticsearchOperations.indexOps(ProductDocument.class);

        if (indexOps.exists()) {
            // Index already exists — nothing to do. This is the normal path on restarts.
            log.info("Index '{}' already exists — skipping creation.", INDEX_NAME);
            return;
        }

        // Index does not exist — create it for the first time.
        log.info("Index '{}' not found. Creating with dense_vector mappings (dims={}, similarity=cosine)...",
                INDEX_NAME, EMBEDDING_DIMS);

        // Step 1: Create the index structure (settings like shard count).
        createIndexWithSettings(indexOps);

        // Step 2: Apply field mappings (how each field is indexed).
        applyMappings(indexOps);

        log.info("Index '{}' created successfully.", INDEX_NAME);
    }

    /**
     * Creates the Elasticsearch index with infrastructure settings.
     *
     * <p>Settings control storage/replication configuration — separate from
     * field mappings which control how data is parsed and indexed.
     *
     * @param indexOps the IndexOperations handle for our index
     */
    private void createIndexWithSettings(IndexOperations indexOps) {
        Map<String, Object> settings = new HashMap<>();
        settings.put("number_of_shards", 1);    // One primary shard (sufficient for dev/small data)
        settings.put("number_of_replicas", 1);  // One replica (set to 0 for single-node dev clusters)

        // Sends: PUT /products { "settings": { "number_of_shards": 1, "number_of_replicas": 1 } }
        boolean created = indexOps.create(settings);
        log.debug("Index create() acknowledged: {}", created);
    }

    /**
     * Applies field mappings to the index using a hybrid strategy:
     * <ol>
     *   <li>Auto-generate mappings for Text, Keyword, and Double_Number fields
     *       from {@link ProductDocument}'s {@code @Field} annotations.</li>
     *   <li>Manually merge the {@code dense_vector} field definitions that
     *       require parameters ({@code dims}, {@code index}, {@code similarity})
     *       not expressible via annotations.</li>
     *   <li>Push the merged mapping to Elasticsearch via {@code putMapping()}.</li>
     * </ol>
     *
     * @param indexOps the IndexOperations handle for our index
     */
    private void applyMappings(IndexOperations indexOps) {
        // Generate the annotation-based mapping document for all @Field-annotated properties.
        // This handles: Text, Keyword, Double_Number, and a stub Dense_Vector entry.
        Document annotationMapping = indexOps.createMapping(ProductDocument.class);

        // The mapping document is structured as:
        //   { "properties": { "fieldName": { "type": "..." }, ... } }
        // We extract the properties map to add/override dense_vector entries.
        @SuppressWarnings("unchecked")
        Map<String, Object> properties =
                (Map<String, Object>) annotationMapping.getOrDefault("properties", new HashMap<>());

        // Override the dense_vector entries with full parameter sets.
        // (The annotation-derived stub may lack "index" and "similarity" params.)
        properties.put("textEmbedding", buildDenseVectorMapping());
        properties.put("imageEmbedding", buildDenseVectorMapping());

        // Put the updated properties back into the mapping document.
        annotationMapping.put("properties", properties);

        log.debug("Applying mapping to index '{}': {} fields defined", INDEX_NAME, properties.size());

        // Sends: PUT /products/_mapping { "properties": { ... } }
        boolean acknowledged = indexOps.putMapping(annotationMapping);
        log.debug("Mapping putMapping() acknowledged: {}", acknowledged);
    }

    /**
     * Builds the Elasticsearch mapping definition for a {@code dense_vector} field.
     *
     * <p>Elasticsearch 8.x dense_vector mapping (JSON equivalent):
     * <pre>
     * {
     *   "type":       "dense_vector",
     *   "dims":       1024,
     *   "index":      true,
     *   "similarity": "cosine"
     * }
     * </pre>
     *
     * <p>Parameter explanations:
     * <ul>
     *   <li>{@code dims} — must match the length of vectors you will store.
     *       Mismatch causes an index-time error.</li>
     *   <li>{@code index: true} — tells Elasticsearch to build an HNSW graph
     *       (Hierarchical Navigable Small World) over the vectors, enabling
     *       approximate nearest neighbor (ANN) queries. Without this, only
     *       exact brute-force search works, which is slow at scale.</li>
     *   <li>{@code similarity: "cosine"} — the distance metric used by HNSW.
     *       Cosine similarity is direction-based (ignores magnitude), which is
     *       ideal for text and image embeddings. Other options: "dot_product",
     *       "l2_norm".</li>
     * </ul>
     *
     * @return a Map representing the dense_vector field mapping
     */
    private Map<String, Object> buildDenseVectorMapping() {
        Map<String, Object> mapping = new HashMap<>();
        mapping.put("type", "dense_vector");
        mapping.put("dims", EMBEDDING_DIMS);
        mapping.put("index", true);           // Enable HNSW index for fast k-NN queries
        mapping.put("similarity", "cosine");  // Cosine distance metric (best for embeddings)
        return mapping;
    }
}
