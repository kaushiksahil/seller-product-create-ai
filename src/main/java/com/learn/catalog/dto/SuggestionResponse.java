package com.learn.catalog.dto;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Response from the AI suggestion endpoint.
 *
 * <p>Contains ONLY the fields the seller asked for — nothing more.
 * The response is a flat JSON object (not nested under a "fields" key).
 *
 * <p>Examples:
 * <pre>
 * // Seller asked for ["category", "subCategory"]
 * { "category": "CLOTHING", "subCategory": "Kurtas" }
 *
 * // Seller asked for all missing fields on a kitchen product
 * {
 *   "category":         "KITCHEN",
 *   "subCategory":      "Pressure Cookers",
 *   "shortDescription": "Heavy-duty stainless steel pressure cooker...",
 *   "longDescription":  "...",
 *   "price":            1299.00
 * }
 * </pre>
 *
 * <p><strong>Why {@code @JsonValue}?</strong>
 * Without it, Jackson would serialize this class as {@code {"fields": {...}}},
 * nesting the map under the field name. {@code @JsonValue} tells Jackson:
 * "serialize this object AS the value returned by this method" — so the
 * response body is the flat map directly.
 *
 * <p>{@code LinkedHashMap} preserves insertion order, so the JSON fields
 * appear in the same order the AI returned them (or requestedFields order).
 */
public class SuggestionResponse {

    private final Map<String, Object> fields;

    public SuggestionResponse(Map<String, Object> fields) {
        // Defensive copy — preserve order with LinkedHashMap
        this.fields = new LinkedHashMap<>(fields);
    }

    /**
     * Serializes this object as the map itself (flat JSON).
     * Jackson uses this value as the entire JSON representation.
     */
    @JsonValue
    public Map<String, Object> getFields() {
        return fields;
    }

    /**
     * Convenience accessor for a single field value.
     * Useful in tests: {@code response.get("category")}
     */
    public Object get(String key) {
        return fields.get(key);
    }

    @Override
    public String toString() {
        return "SuggestionResponse" + fields;
    }
}
