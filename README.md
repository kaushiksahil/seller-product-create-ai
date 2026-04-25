# AI Product Catalog

Spring Boot service that lets B2B sellers create and enrich product catalog
entries with AI assistance. MongoDB is the source of truth; Elasticsearch
provides vector + hybrid search; OpenAI (GPT-4o + text-embedding-3-small)
powers image understanding, semantic similarity, and field auto-fill.

---

## Tech Stack

| Layer | Choice |
|---|---|
| Language / Build | Java 17, Maven |
| Framework | Spring Boot 3.3.4 |
| AI | Spring AI 1.0.0 + OpenAI (GPT-4o, text-embedding-3-small @ 1024 dims) |
| Primary store | MongoDB |
| Search store | Elasticsearch (HNSW dense_vector kNN + keyword filters) |
| Misc | Lombok, Jackson, Bean Validation |

---

## High-level Architecture

```
        ┌────────────────┐
client ─►│ AiController   │── /api/ai/suggest         (single, JSON)
        │ ProductController│── /api/products/*         (CRUD)
        └──────┬─────────┘
               │
               ▼
        ┌──────────────────────────┐         ┌─────────────────┐
        │ AiSuggestionService      │◄───────►│ EmbeddingService │── OpenAI
        │  + suggestFieldsAsync    │         └─────────────────┘
        │ HybridSearchService      │
        │ ProductSyncService       │
        │ CsvProductImageParser    │
        └─────┬─────────────┬──────┘
              │             │
              ▼             ▼
          MongoDB     Elasticsearch
          (truth)     (vector + filters)
```

- **MongoDB** = source of truth for products.
- **Elasticsearch** = derived index, rebuilt by `ProductSyncService` on every
  create/update. Holds text + image embeddings used for kNN similarity.
- **AI suggestion flow** (`/api/ai/suggest`): build embeddings → kNN search →
  cold-start vs warm-catalog prompt → GPT-4o JSON-mode → filtered response.
- **Bulk CSV flow** (`/api/ai/bulk-suggest`): same per-row pipeline, fanned
  out in parallel on a dedicated `bulkSuggestExecutor` thread pool.

---

## Endpoints (overview)

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/products` | Create product (Mongo + ES sync) |
| `PUT`  | `/api/products/{id}` | Update product |
| `GET`  | `/api/products/{id}` | Fetch by id |
| `GET`  | `/api/products?sellerId=...` | List by seller |
| `DELETE` | `/api/products/{id}` | Delete product |
| `POST` | `/api/ai/suggest` | AI-fill missing/requested product fields (single JSON) |
| `POST` | `/api/ai/bulk-suggest` | AI-fill for many image URLs via CSV upload (parallel) |

---

## Prerequisites

- Java 17+
- Maven 3.9+
- MongoDB running on `localhost:27017`
- Elasticsearch 8.x running on `http://localhost:9200`
- OpenAI API key with access to `gpt-4o` and `text-embedding-3-small`

---

## Configuration

Set the API key as an environment variable (never commit it):

```
export OPENAI_API_KEY=sk-...
```

All other settings live in [`src/main/resources/application.yml`](src/main/resources/application.yml).
Highlights:

- `spring.data.mongodb.uri` — MongoDB connection string
- `spring.elasticsearch.uris` — Elasticsearch endpoint
- `spring.ai.openai.embedding.options.dimensions` — must stay `1024`
  (must match the ES index mapping)
- `bulk-suggest.executor.*` — pool size for parallel CSV processing
  (default core/max = 8; raise on higher OpenAI tiers)

---

## Run

```bash
# from project root
mvn clean spring-boot:run
```

Service starts on `http://localhost:8080`.

On first boot, `ElasticsearchIndexInitializer` creates the `products` index
with the correct mapping (1024-dim dense_vectors + keyword filters).

---

## Project Layout

```
src/main/java/com/learn/catalog/
├── CatalogApplication.java          # entry point
├── config/                          # ES index init, async pool
├── controller/                      # AiController, ProductController
├── dto/                             # request/response DTOs
├── exception/                       # GlobalExceptionHandler + custom exceptions
├── model/                           # Product, Variant, PricingTier, ProductDocument
├── repository/                      # Mongo + ES repositories
└── service/                         # AI, embeddings, sync, hybrid search, CSV parser
```

---

## Key Design Notes

- **Image embedding trick** — no separate vision-embedding model. GPT-4o
  Vision describes the image in text, and that description is embedded with
  `text-embedding-3-small`. One model, cross-modal search.
- **Two-mode ES sync** — full sync regenerates embeddings; lightweight sync
  preserves them when only non-semantic fields change, saving OpenAI cost.
- **JSON-mode LLM calls** — every AI suggestion call uses OpenAI JSON mode,
  so responses are guaranteed parseable.
- **Image fields excluded from suggestion** — `productImages` and variant
  `imageUrls` are seller-supplied; the AI never invents them.
- **Parallel bulk CSV** — `@Async` fan-out on a bounded pool turns N rows
  into ~one row's wall-clock time (bounded by OpenAI latency, not row count).

---

## License

Internal / learning project.
