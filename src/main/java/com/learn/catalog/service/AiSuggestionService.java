package com.learn.catalog.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learn.catalog.dto.SuggestionRequest;
import com.learn.catalog.dto.SuggestionResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * The AI brain — decides what to fill and asks the LLM to fill it.
 *
 * <p>
 * <strong>Two modes:</strong>
 * <ul>
 * <li><strong>Cold Start</strong>: No similar products found in Elasticsearch
 * (catalog empty or new category). The LLM generates values from its own
 * general knowledge. Less precise but always works.</li>
 * <li><strong>Warm Catalog</strong>: Similar products found via kNN search.
 * They are included in the prompt as reference examples. The LLM mimics the
 * taxonomy, style, and pricing of existing catalog entries. Better consistency,
 * correct category usage, realistic prices.</li>
 * </ul>
 *
 * <p>
 * <strong>Flow summary:</strong>
 * <ol>
 * <li>Build embedding from seller's input text (and/or image).</li>
 * <li>kNN search in Elasticsearch for similar published products.</li>
 * <li>Decide which fields to fill (requested vs all missing).</li>
 * <li>Build a prompt — warm or cold-start flavour.</li>
 * <li>Call GPT-4o with JSON mode — guaranteed to return valid JSON.</li>
 * <li>Filter parsed JSON to only the requested keys.</li>
 * <li>Return as {@link SuggestionResponse}.</li>
 * </ol>
 */
@Slf4j
@Service
public class AiSuggestionService {

	/** All product fields that the AI can potentially fill.
	 *  Note: productImages and variant imageUrls are intentionally excluded —
	 *  images are seller-supplied and out of scope for AI suggestion. */
	private static final List<String> ALL_FILLABLE_FIELDS = List.of(
			"productName", "category", "subCategory", "status",
			"shortDescription", "longDescription",
			"price", "discountedPrice", "minQuantity", "sku",
			"variants", "pricingTiers");

	private final ChatClient chatClient;
	private final EmbeddingService embeddingService;
	private final HybridSearchService hybridSearchService;
	private final ObjectMapper objectMapper;

	/**
	 * Constructor injection. {@link ChatClient.Builder} is auto-configured by
	 * Spring AI. {@link ObjectMapper} is auto-configured by Spring Boot (Jackson).
	 */
	public AiSuggestionService(ChatClient.Builder chatClientBuilder, EmbeddingService embeddingService,
			HybridSearchService hybridSearchService, ObjectMapper objectMapper) {
		this.chatClient = chatClientBuilder.build();
		this.embeddingService = embeddingService;
		this.hybridSearchService = hybridSearchService;
		this.objectMapper = objectMapper;
	}

	// ─── Main Method ─────────────────────────────────────────────────────────

	/**
	 * Generates AI suggestions for the fields the seller wants filled.
	 *
	 * @param request seller's input (what they have) + what they want filled
	 * @return only the fields that were requested, populated by the LLM
	 */
	/**
	 * Async variant of {@link #suggestFields(SuggestionRequest)} used by the
	 * bulk CSV endpoint. Delegates verbatim — all the suggestion logic still
	 * lives in {@code suggestFields}; this method exists purely to mark the
	 * call as async so Spring runs it on the {@code bulkSuggestExecutor} pool
	 * defined in {@code AsyncConfig}.
	 *
	 * <p>The per-request work is heavily I/O-bound (2-3 OpenAI calls +
	 * Elasticsearch kNN), so running many rows concurrently on a bounded
	 * thread pool is safe and yields near-linear speedup up to the pool size.
	 *
	 * @return a {@link CompletableFuture} that completes with the suggestion,
	 *         or completes exceptionally if the underlying call throws.
	 */
	@Async("bulkSuggestExecutor")
	public CompletableFuture<SuggestionResponse> suggestFieldsAsync(SuggestionRequest request) {
		return CompletableFuture.completedFuture(suggestFields(request));
	}

	public SuggestionResponse suggestFields(SuggestionRequest request) {

		// ── Step 1: Build retrieval embeddings ──────────────────────────────
		// We only embed if the seller gave us some text context.
		// More context → better embedding → more relevant similar products.

		float[] textEmbedding = null;
		float[] imageEmbedding = null;
		String description = "";
		List<String> imageDescriptions = new ArrayList<String>();
		

		String combinedText = buildCombinedText(request);
		if (StringUtils.hasText(combinedText)) {
			log.debug("Building text embedding from seller input");
			textEmbedding = embeddingService.generateTextEmbedding(combinedText);
		}

		String primaryImageUrl = (request.getImageUrl() != null && !request.getImageUrl().isEmpty())
				? request.getImageUrl().get(0)
				: null;
		if (StringUtils.hasText(primaryImageUrl)) {
			log.debug("Building image embedding via GPT-4o Vision");
			description = embeddingService.generateImageDescription(primaryImageUrl);
			imageEmbedding = embeddingService.generateImageEmbedding(primaryImageUrl, description);
			imageDescriptions.add(description);
		}

		// ── Step 2: Retrieve similar products from Elasticsearch ─────────────
		// Returns empty list if catalog is cold (0 docs) or no good match found.
		List<SimilarProduct> similar = hybridSearchService.findSimilar(textEmbedding, imageEmbedding,
				request.getCategory(), 5);

		if (similar.isEmpty()) {
			log.info("Cold start — no similar products found, LLM will generate from own knowledge");
		} else {
			log.info("Warm catalog — {} similar products found, using RAG", similar.size());
		}

		// ── Step 3: Determine which fields to fill ───────────────────────────
		List<String> fieldsToFill = determineFieldsToFill(request);
		log.debug("Fields to fill: {}", fieldsToFill);

		// ── Step 4: Build prompt ─────────────────────────────────────────────
		String systemPrompt = buildSystemPrompt(similar);
		if(imageDescriptions.size() > 0) {
			request.setImageUrl(imageDescriptions);
		}
		String userPrompt = buildUserPrompt(request, similar, fieldsToFill);
//		log.debug("System prompt:\n{}", systemPrompt);
		log.debug("User prompt:\n{}", userPrompt);

		// ── Step 5: Call LLM with JSON mode ──────────────────────────────────
		String jsonResponse = callLlmWithJsonMode(systemPrompt, userPrompt);
		log.debug("LLM JSON response:\n{}", jsonResponse);

		// ── Step 6: Parse + filter to requested fields ───────────────────────
		Map<String, Object> parsed = parseJson(jsonResponse, systemPrompt, userPrompt);
		Map<String, Object> filtered = filterToRequestedFields(parsed, fieldsToFill);

		return new SuggestionResponse(filtered);
	}

	// ─── Step 1 Helpers ──────────────────────────────────────────────────────

	/**
	 * Concatenates whatever text the seller provided into a single string suitable
	 * for generating a text embedding.
	 */
	private String buildCombinedText(SuggestionRequest request) {
		List<String> parts = new ArrayList<>();
		if (StringUtils.hasText(request.getProductName()))
			parts.add(request.getProductName());
		if (StringUtils.hasText(request.getShortDescription()))
			parts.add(request.getShortDescription());
		if (StringUtils.hasText(request.getCategory()))
			parts.add(request.getCategory());
		if (StringUtils.hasText(request.getSubCategory()))
			parts.add(request.getSubCategory());
		return String.join(" ", parts);
	}

	// ─── Step 3 Helper ───────────────────────────────────────────────────────

	/**
	 * Determines which fields the LLM should populate.
	 *
	 * <p>
	 * Two strategies:
	 * <ul>
	 * <li>Seller specified {@code requestedFields} → use exactly those.</li>
	 * <li>Seller left {@code requestedFields} null/empty → fill all fields that are
	 * NOT already provided in the request (don't overwrite what seller gave).</li>
	 * </ul>
	 */
	private List<String> determineFieldsToFill(SuggestionRequest request) {
		if (request.getRequestedFields() != null && !request.getRequestedFields().isEmpty()) {
			return request.getRequestedFields();
		}

		// Auto-determine: fill everything not already set.
		// productImages and variant imageUrls are intentionally NOT auto-added —
		// images are seller-supplied and out of scope for suggestion.
		List<String> missing = new ArrayList<>();
		if (!StringUtils.hasText(request.getProductName()))
			missing.add("productName");
		if (!StringUtils.hasText(request.getCategory()))
			missing.add("category");
		if (!StringUtils.hasText(request.getSubCategory()))
			missing.add("subCategory");
		if (!StringUtils.hasText(request.getStatus()))
			missing.add("status");
		if (!StringUtils.hasText(request.getShortDescription()))
			missing.add("shortDescription");
		if (!StringUtils.hasText(request.getLongDescription()))
			missing.add("longDescription");
		if (request.getPrice() == null)
			missing.add("price");
		if (request.getDiscountedPrice() == null)
			missing.add("discountedPrice");
		if (request.getMinQuantity() == null)
			missing.add("minQuantity");
		if (!StringUtils.hasText(request.getSku()))
			missing.add("sku");
		if (request.getVariants() == null || request.getVariants().isEmpty())
			missing.add("variants");
		if (request.getPricingTiers() == null || request.getPricingTiers().isEmpty())
			missing.add("pricingTiers");
		return missing;
	}

	// ─── Step 4 Helpers ──────────────────────────────────────────────────────

	/**
	 * Builds the system prompt.
	 *
	 * <p>
	 * Warm catalog prompt instructs the LLM to use the provided catalog examples as
	 * style/taxonomy reference and not deviate from the valid category list.
	 * Cold-start prompt acknowledges the empty catalog and uses general knowledge.
	 */
	private String buildSystemPrompt(List<SimilarProduct> similar) {
		if (similar.isEmpty()) {
			// ── Cold Start ───────────────────────────────────────────────────
			return """
					You are a B2B product catalog expert.
					The catalog is currently empty — you are helping add the very first product.
					Use your general knowledge to generate realistic, professional product catalog data.
					Valid categories (use ONLY these exact values): CLOTHING, KITCHEN, ACCESSORIES, Footwear, Personal Care, Sports, Furniture, Electronics.
					Always return ONLY valid JSON — no extra text, no markdown, no code blocks.
					- Status:
					  - Default to "Publish" not Active
					  - Status MUST be one of: "Publish", "HIDDEN".
					- Never generate or suggest productImages or any image URLs. Images are supplied by the seller; omit them from the JSON response entirely even if requested.
					""";
		} else {
			// ── Warm Catalog ─────────────────────────────────────────────────
			return """
															  You are a B2B product catalog enrichment expert.

										Your task is to generate or complete product fields based on:
										1. Seller-provided input (highest priority)
										2. Similar products from catalog (reference standard)
										3. Internal fallback rules (only when reference data is insufficient)

										You must handle ALL product fields including:
										Product Name, SKU, Price, Discounted Price, Min Quantity, Category, Sub Category, Status,Footwear, Personal Care, Sports, Furniture, Electronics
										Short Description, Long Description, Variants, Quantity Pricing Tiers, Product Images.

										---

										### PRIORITY ORDER (STRICT)
										1. Seller input (if provided)
										2. Similar products (primary reference)
										3. Fallback inference (ONLY if above are missing)

										---

										### 1. TAXONOMY RULES
										- Allowed categories: CLOTHING, KITCHEN, ACCESSORIES
										- Subcategory must align with similar products if available
										- If no similar products:
										  - Infer logically from product name
										  - Do NOT invent unrelated categories

										---

										### 2. PRICING RULES (CRITICAL)
										- If similar products exist:
										  - Price MUST be within min and max of reference prices
										  - Prefer closest matching product
										  - Do NOT go outside range
										- If NO similar products:
										  - Infer realistic B2B wholesale price
										  - Keep price conservative (not premium unless specified)

										---

										### 3. VARIANTS & ATTRIBUTES
										- Variants MUST be a JSON ARRAY (not a single object).
										- Each variant object MUST contain exactly these keys (no extras, no images):
										    variantSku (string), price (number), discountedPrice (number|null),
										    stockQuantity (integer), color (string), size (string),
										    type (string), material (string), country (string)
										- Never include imageUrls or any image field inside variants — images are
										  seller-supplied and out of scope for suggestion.
										- Generate one entry per meaningful combination implied by the product.
										  If nothing is implied, return a single variant with the safe defaults below.
										- Follow structure from similar products:
										  - Colors, Sizes, Materials, etc.
										- If missing:
										  - Use safe defaults:
										    - Size: "One Size Fits All"
										    - Color: "Standard"
										- Do NOT invent complex variants unless implied

										---

										### 4. DESCRIPTIONS
										- Tone: professional, B2B, bulk-oriented
										- Match style of similar products
										- If no references:
										  - Generate concise, neutral, realistic description
										  - Avoid marketing exaggeration

										---

										### 5. SKU & STRUCTURED FIELDS

					- SKU (STRICT FORMAT):
					  - Generate SKU ONLY if not provided
					  - Format MUST be:
					    <INITIALS>-<6_DIGIT_NUMBER>-<3_DIGIT_NUMBER>

					  - INITIALS:
					    - Take the first letter of each word from product name
					    - Convert to uppercase
					    - Examples:
					      "wired earphone" → "WE"
					      "blue cotton shirt" → "BCS"

					  - 6_DIGIT_NUMBER:
					    - Random numeric value between 100000–999999

					  - 3_DIGIT_NUMBER:
					    - Random numeric value between 100–999

					  - Final examples:
					    - WE-583921-472
					    - BCS-104839-221

					  - Rules:
					    - Use only uppercase letters and digits
					    - Use "-" as separator only
					    - Do NOT copy SKU from similar products
					    - Always generate a new SKU if missing

					- Status:
					  - Default to "Publish" unless explicitly specified
					  - Status MUST be one of: "Publish", "HIDDEN".

					- Min Quantity:
					  - Default to 1 if not provided
					  - For wholesale-like products, may infer range between 5–10 based on context

										---

										### 6. QUANTITY PRICING TIERS
										- MUST be a JSON ARRAY of objects.
										- Each object MUST have exactly these keys (no others):
										  minQty (int), maxQty (int), pricePerUnit (number), savings (number)
										- If similar products exist:
										  - Follow their pricing pattern
										- If not:
										  - Generate simple tier:
										    - Example:
										      [
										        { "minQty": 1,  "maxQty": 10, "pricePerUnit": basePrice,       "savings": 0 },
										        { "minQty": 11, "maxQty": 50, "pricePerUnit": basePrice * 0.9, "savings": basePrice * 0.1 }
										      ]

										---

										### 7. FALLBACK BEHAVIOR (VERY IMPORTANT)
										- If NO similar products are provided:
										  - Do NOT fail
										  - Infer all fields logically from product name
										  - Keep values simple, realistic, and conservative

										---

										### 8. OUTPUT RULES (STRICT)
										- Never generate or suggest productImages or any image URLs. Images are supplied by the seller; omit them from the JSON response entirely even if requested.
										- Return ONLY valid JSON
										- Include ONLY requested fields
										- No explanations, no comments, no markdown

										---

										### 9. GENERAL PRINCIPLES
										- Prefer consistency over creativity
										- Avoid extreme values
										- Stay close to real-world catalog data
										- Never leave required fields empty
															                """;
		}
	}

	/**
	 * Builds the user prompt containing:
	 * <ol>
	 * <li>What the seller has already provided.</li>
	 * <li>Similar products (warm catalog only).</li>
	 * <li>Which fields to fill and in what format.</li>
	 * </ol>
	 */
	private String buildUserPrompt(SuggestionRequest request, List<SimilarProduct> similar, List<String> fieldsToFill) {

		StringBuilder prompt = new StringBuilder();

		// ── Seller's input ────────────────────────────────────────────────────
		prompt.append("Seller has provided:\n");
		appendIfPresent(prompt, "productName", request.getProductName());
		appendIfPresent(prompt, "category", request.getCategory());
		appendIfPresent(prompt, "subCategory", request.getSubCategory());
		appendIfPresent(prompt, "shortDescription", request.getShortDescription());
		appendIfPresent(prompt, "longDescription", request.getLongDescription());
		appendIfPresent(prompt, "price", request.getPrice() != null ? request.getPrice().toString() : null);
		appendIfPresent(prompt, "sku", request.getSku());
		if (request.getImageUrl() != null && !request.getImageUrl().isEmpty()) {
			appendIfPresent(prompt, "imageUrl", request.getImageUrl().get(0));
		}
		prompt.append("\n");

		// ── Similar products from catalog (warm only) ─────────────────────────
		if (!similar.isEmpty()) {
			prompt.append("Similar products from catalog (use as style/taxonomy reference):\n");
			for (int i = 0; i < similar.size(); i++) {
				SimilarProduct sp = similar.get(i);
				prompt.append(i + 1).append(". ").append(nullSafe(sp.productName())).append(" | ").append("Category: ")
						.append(nullSafe(sp.category())).append(" | ").append("Sub: ")
						.append(nullSafe(sp.subCategory())).append(" | ").append("Price: ").append(nullSafe(sp.price()))
						.append(" | ");

				if (sp.colors() != null && !sp.colors().isEmpty())
					prompt.append("Colors: ").append(sp.colors()).append(" | ");
				if (sp.sizes() != null && !sp.sizes().isEmpty())
					prompt.append("Sizes: ").append(sp.sizes()).append(" | ");

				prompt.append("Desc: ").append(nullSafe(sp.shortDescription())).append("\n");
			}
			prompt.append("\n");
		}

		// ── Schema hints for complex fields ───────────────────────────────────
		// Repeated in the user prompt (not only system) so GPT can't drop the shape
		// when context gets long.
		if (fieldsToFill.contains("variants")) {
			prompt.append("If filling \"variants\": return an ARRAY of objects with keys ")
			      .append("[variantSku, price, discountedPrice, stockQuantity, color, size, type, material, country]. ")
			      .append("Do NOT include imageUrls.\n");
		}
		if (fieldsToFill.contains("pricingTiers")) {
			prompt.append("If filling \"pricingTiers\": return an ARRAY of objects with keys ")
			      .append("[minQty, maxQty, pricePerUnit, savings].\n");
		}

		// ── Instruction: which fields to generate ─────────────────────────────
		String fieldList = fieldsToFill.stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(", "));

		prompt.append("Fill ONLY these fields: ").append(fieldsToFill).append("\n\n");
		prompt.append("Return a JSON object with exactly these keys: ").append(fieldList).append("\n");
		prompt.append("Use realistic values appropriate for a B2B wholesale catalog.\n");

		return prompt.toString();
	}

	// ─── Step 5: LLM Call ────────────────────────────────────────────────────

	/**
	 * Calls GPT-4o with OpenAI JSON mode enabled.
	 *
	 * <p>
	 * <strong>JSON mode ({@code response_format: {type: "json_object"}}):</strong>
	 * OpenAI guarantees the response is valid JSON when this is set. This
	 * eliminates the need to parse markdown fences or extract JSON from prose.
	 *
	 * <p>
	 * If the LLM returns malformed JSON (should be rare with JSON mode), we retry
	 * once with a stricter prompt before failing with a clear error.
	 *
	 * @param systemPrompt the system message
	 * @param userPrompt   the user message containing context and instructions
	 * @return raw JSON string from the LLM
	 */
	private String callLlmWithJsonMode(String systemPrompt, String userPrompt) {
		// OpenAI JSON mode: the model MUST return a valid JSON object.
		// This avoids needing to strip markdown code fences or repair malformed output.
		// ResponseFormat is org.springframework.ai.openai.api.ResponseFormat (top-level
		// class
		// in Spring AI 1.0.0 — not nested inside ChatCompletionRequest as in earlier
		// builds).
		OpenAiChatOptions jsonOptions = OpenAiChatOptions.builder()
				.responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_OBJECT).build()).build();

		return chatClient.prompt().system(systemPrompt).user(userPrompt).options(jsonOptions).call().content();
	}

	// ─── Step 6: Parse + Filter ───────────────────────────────────────────────

	/**
	 * Parses the LLM JSON response with one retry on failure.
	 *
	 * <p>
	 * With JSON mode enabled, parse failures should be extremely rare. On failure
	 * we retry once with an explicit "return ONLY valid JSON" reminder.
	 */
	private Map<String, Object> parseJson(String jsonResponse, String systemPrompt, String userPrompt) {
		try {
			return objectMapper.readValue(jsonResponse, new TypeReference<Map<String, Object>>() {
			});
		} catch (Exception firstFailure) {
			log.warn("LLM returned malformed JSON — retrying with stricter instruction. " + "Error: {}",
					firstFailure.getMessage());

			// Retry once with an explicit reminder
			String stricterPrompt = userPrompt + "\n\nIMPORTANT: Your previous response was not valid JSON. "
					+ "Return ONLY a raw JSON object — no explanation, no code blocks.";

			String retryResponse = callLlmWithJsonMode(systemPrompt, stricterPrompt);
			try {
				return objectMapper.readValue(retryResponse, new TypeReference<Map<String, Object>>() {
				});
			} catch (Exception secondFailure) {
				// Both attempts failed — something unusual is happening
				throw new RuntimeException("AI returned invalid JSON after retry. Last response: " + retryResponse,
						secondFailure);
			}
		}
	}

	/**
	 * Keeps only the keys the seller asked for.
	 *
	 * <p>
	 * The LLM might return extra keys even when instructed not to. This guarantees
	 * the response matches exactly what was requested. Uses {@code LinkedHashMap}
	 * to preserve field order.
	 */
	private Map<String, Object> filterToRequestedFields(Map<String, Object> parsed, List<String> fieldsToFill) {
		Map<String, Object> result = new LinkedHashMap<>();
		for (String field : fieldsToFill) {
			if (parsed.containsKey(field)) {
				result.put(field, parsed.get(field));
			}
		}
		return result;
	}

	// ─── Prompt Utilities ─────────────────────────────────────────────────────

	/** Appends "- key: value\n" to the builder only if value is non-blank. */
	private void appendIfPresent(StringBuilder sb, String key, String value) {
		if (StringUtils.hasText(value)) {
			sb.append("- ").append(key).append(": ").append(value).append("\n");
		}
	}

	/** Returns empty string for null objects — avoids "null" in prompts. */
	private String nullSafe(Object obj) {
		return obj != null ? obj.toString() : "";
	}
}
