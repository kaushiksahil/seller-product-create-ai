package com.learn.catalog.controller;

import com.learn.catalog.dto.BulkSuggestionResult;
import com.learn.catalog.dto.SuggestionRequest;
import com.learn.catalog.dto.SuggestionResponse;
import com.learn.catalog.service.AiSuggestionService;
import com.learn.catalog.service.CsvProductImageParser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * REST controller exposing the AI auto-fill endpoint.
 *
 * <p>This is intentionally thin — no business logic lives here.
 * The controller's only job is to:
 * <ol>
 *   <li>Accept and validate the incoming HTTP request.</li>
 *   <li>Delegate to {@link AiSuggestionService}.</li>
 *   <li>Return the response with the appropriate HTTP status.</li>
 * </ol>
 *
 * <p><strong>Endpoint:</strong> {@code POST /api/ai/suggest}
 *
 * <p><strong>Example requests:</strong>
 *
 * <pre>
 * // 1. Cold start — only a name, ask for all remaining fields
 * POST /api/ai/suggest
 * {
 *   "sellerId":    "seller_001",
 *   "productName": "Stainless Steel Pressure Cooker"
 * }
 * → LLM generates: category, subCategory, shortDescription, longDescription, price, sku
 *
 * // 2. Partial input — ask for specific fields only
 * POST /api/ai/suggest
 * {
 *   "sellerId":       "seller_001",
 *   "productName":    "Blue Cotton Kurta",
 *   "requestedFields": ["category", "subCategory", "shortDescription", "longDescription", "price"]
 * }
 * → Returns exactly those 5 fields
 *
 * // 3. With image — AI describes image via Vision, uses it for similarity search
 * POST /api/ai/suggest
 * {
 *   "sellerId":       "seller_001",
 *   "imageUrl":       "https://cdn.example.com/product-img.jpg",
 *   "requestedFields": ["productName", "category", "shortDescription"]
 * }
 * → Returns 3 fields inferred from the image
 *
 * // 4. Warm catalog — specific fields from similar products
 * POST /api/ai/suggest
 * {
 *   "sellerId":       "seller_001",
 *   "productName":    "Red Silk Saree",
 *   "category":       "CLOTHING",
 *   "requestedFields": ["subCategory", "shortDescription", "price"]
 * }
 * → Returns 3 fields styled to match existing CLOTHING products
 * </pre>
 */
@Slf4j
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Validated
public class AiController {

    private final AiSuggestionService aiSuggestionService;
    private final CsvProductImageParser csvProductImageParser;

    /**
     * Suggests values for requested product fields using AI.
     *
     * <p>{@code @Valid} triggers Jakarta Bean Validation on {@link SuggestionRequest}.
     * If {@code sellerId} is blank, Spring returns a 400 Bad Request automatically
     * (via {@code MethodArgumentNotValidException}) before this method is even called.
     *
     * @param request the seller's input + list of fields they want filled
     * @return 200 OK with only the requested fields populated by the LLM
     */
    @PostMapping("/suggest")
    public ResponseEntity<SuggestionResponse> suggest(
            @Valid @RequestBody SuggestionRequest request) {

        log.info("AI suggestion request from seller='{}' — requestedFields={}",
            request.getSellerId(), request.getRequestedFields());

        SuggestionResponse response = aiSuggestionService.suggestFields(request);

        log.info("AI suggestion complete — returned fields: {}", response.getFields().keySet());
        return ResponseEntity.ok(response);
    }

    /**
     * Bulk variant of {@code /suggest}: accepts a CSV with a single column
     * {@code productimages} and runs the same suggestion flow for every URL row.
     *
     * <p><strong>CSV contract:</strong>
     * <ul>
     *   <li>File must have a {@code .csv} extension — anything else → 400.</li>
     *   <li>Must contain exactly one column named {@code productimages} — any
     *       other header (missing, renamed, extra columns) → 400.</li>
     *   <li>Blank rows are silently ignored.</li>
     * </ul>
     *
     * <p><strong>Per-row semantics:</strong> a failure on one row (bad URL,
     * OpenAI error, etc.) does NOT abort the batch. That row is returned with
     * {@code status: "failed"} and an {@code error} message; the rest still
     * succeed. The overall HTTP status is 200 OK as long as the CSV itself is
     * valid.
     *
     * <p><strong>Example:</strong>
     * <pre>
     * curl -X POST "http://localhost:8080/api/ai/bulk-suggest?sellerId=seller_001" \
     *      -F "file=@products.csv"
     * </pre>
     *
     * @param sellerId seller identifier (required — taken from query/form param,
     *                 not from the CSV, so the CSV stays strictly single-column)
     * @param file     the uploaded CSV
     * @return 200 OK with a JSON array of {@link BulkSuggestionResult} entries
     */
    @PostMapping(value = "/bulk-suggest", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<BulkSuggestionResult>> bulkSuggest(
            @RequestParam("sellerId") @NotBlank(message = "sellerId is required") String sellerId,
            @RequestParam("file") MultipartFile file) {

        log.info("Bulk AI suggestion — seller='{}', filename='{}', size={}B",
            sellerId, file.getOriginalFilename(), file.getSize());

        List<String> urls = csvProductImageParser.parse(file);

        // ── Fan-out: submit every row to the bulkSuggestExecutor pool ─────
        // Each future is kicked off immediately and runs on a dedicated
        // thread. Submission order == row order, which we rely on below.
        List<CompletableFuture<SuggestionResponse>> futures = new ArrayList<>(urls.size());
        for (String url : urls) {
            SuggestionRequest req = new SuggestionRequest();
            req.setSellerId(sellerId);
            req.setImageUrl(List.of(url));
            // requestedFields left null → AiSuggestionService auto-fills ALL
            // non-image product fields (name, category, descriptions, price,
            // variants, pricingTiers, etc.).
            futures.add(aiSuggestionService.suggestFieldsAsync(req));
        }

        // ── Fan-in: walk the futures in the original row order and collect.
        // Using .join() here blocks the controller thread until each future
        // completes — but the work is already running in parallel on the pool,
        // so total wall time is bounded by the slowest row, not the sum.
        List<BulkSuggestionResult> results = new ArrayList<>(urls.size());
        for (int i = 0; i < urls.size(); i++) {
            String url = urls.get(i);
            int rowNum = i + 1;

            try {
                SuggestionResponse resp = futures.get(i).join();
                results.add(BulkSuggestionResult.builder()
                    .row(rowNum)
                    .imageUrl(url)
                    .status("success")
                    .suggestion(resp.getFields())
                    .build());

            } catch (CompletionException ce) {
                // Unwrap — .join() wraps the real exception in CompletionException.
                Throwable cause = ce.getCause() != null ? ce.getCause() : ce;
                log.warn("Bulk-suggest row {} failed for url='{}': {}", rowNum, url, cause.getMessage());
                results.add(BulkSuggestionResult.builder()
                    .row(rowNum)
                    .imageUrl(url)
                    .status("failed")
                    .error(cause.getMessage())
                    .build());

            } catch (Exception ex) {
                log.warn("Bulk-suggest row {} failed for url='{}': {}", rowNum, url, ex.getMessage());
                results.add(BulkSuggestionResult.builder()
                    .row(rowNum)
                    .imageUrl(url)
                    .status("failed")
                    .error(ex.getMessage())
                    .build());
            }
        }

        long successCount = results.stream().filter(r -> "success".equals(r.getStatus())).count();
        log.info("Bulk suggestion complete (parallel) — {} rows, {} success, {} failed",
            results.size(), successCount, results.size() - successCount);

        return ResponseEntity.ok(results);
    }
}
