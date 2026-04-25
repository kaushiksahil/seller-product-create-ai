package com.learn.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Per-row result for the bulk CSV suggestion endpoint
 * ({@code POST /api/ai/bulk-suggest}).
 *
 * <p>The controller returns a {@code List<BulkSuggestionResult>} which Jackson
 * serializes as a JSON array — one entry per CSV row that had a non-blank URL.
 *
 * <p>On success: {@link #suggestion} is populated with the same
 * {@code Map<String,Object>} shape that {@code SuggestionResponse.getFields()}
 * returns (i.e., all AI-filled product fields — no image fields).
 * On failure: {@link #error} is populated with the exception message.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BulkSuggestionResult {

    /** 1-based row number (counted after the header). */
    private int row;

    /** Echoed image URL from the CSV row. */
    private String imageUrl;

    /** "success" when suggestion was generated; "failed" when an error occurred. */
    private String status;

    /** AI-generated product fields. Present only when {@link #status} is "success". */
    private Map<String, Object> suggestion;

    /** Human-readable error message. Present only when {@link #status} is "failed". */
    private String error;
}
