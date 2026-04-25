package com.learn.catalog.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Centralized exception handler for all REST controllers.
 *
 * <p>{@code @RestControllerAdvice} is a combination of {@code @ControllerAdvice}
 * (intercepts exceptions from all controllers) and {@code @ResponseBody}
 * (auto-serializes the return value to JSON). Without this class, Spring would
 * return a generic HTML error page or a stack trace.
 *
 * <p>Every handler returns a consistent JSON shape:
 * <pre>
 *   { "error": "NOT_FOUND", "message": "Product not found: abc123" }
 * </pre>
 *
 * <p>The 500 handler deliberately uses a generic message to avoid leaking
 * internal implementation details (file paths, class names, SQL, etc.)
 * to clients. The full exception IS logged server-side for debugging.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // ─── 404 Not Found ────────────────────────────────────────────────────────

    /**
     * Handles {@link NotFoundException} thrown by service methods when a
     * requested resource does not exist in MongoDB or Elasticsearch.
     */
    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<Map<String, String>> handleNotFound(NotFoundException ex) {
        log.warn("Resource not found: {}", ex.getMessage());
        return ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(Map.of("error", "NOT_FOUND", "message", ex.getMessage()));
    }

    // ─── 400 Bad Request — Validation ─────────────────────────────────────────

    /**
     * Handles Jakarta Bean Validation failures from {@code @Valid} on request bodies.
     *
     * <p>Spring throws {@link MethodArgumentNotValidException} when an annotated
     * field fails its constraint (e.g., {@code @NotBlank sellerId} is missing).
     * This handler collects all field errors into a single readable message.
     *
     * <p>Example response:
     * <pre>
     *   { "error": "VALIDATION_FAILED",
     *     "message": "sellerId: must not be blank" }
     * </pre>
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(
            MethodArgumentNotValidException ex) {

        // Collect all field-level validation errors into one message
        String message = ex.getBindingResult().getFieldErrors().stream()
            .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
            .collect(Collectors.joining("; "));

        log.warn("Validation failed: {}", message);
        return ResponseEntity
            .badRequest()
            .body(Map.of("error", "VALIDATION_FAILED", "message", message));
    }

    // ─── 400 Bad Request — Business Logic ─────────────────────────────────────

    /**
     * Handles {@link IllegalArgumentException} thrown when caller input is
     * logically invalid (e.g., empty text for embedding, malformed image URL).
     *
     * <p>These are expected "bad input" errors — no stack trace needed in logs.
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(
            IllegalArgumentException ex) {
        log.warn("Invalid input: {}", ex.getMessage());
        return ResponseEntity
            .badRequest()
            .body(Map.of("error", "INVALID_INPUT", "message", ex.getMessage()));
    }

    // ─── Client disconnected (benign, not a server error) ────────────────────

    /**
     * Handles the case where the client (browser / Postman / curl) closed the
     * connection before the server finished writing the response body. Typical
     * trigger: long-running endpoint like {@code /api/ai/bulk-suggest} finishes
     * after the client's request-timeout elapsed.
     *
     * <p>The server's work is already done; we just can't deliver the bytes.
     * Returning anything here is pointless (the socket is gone), so we return
     * {@code null} — Spring will skip writing a response body. We log at INFO
     * (not ERROR) so this doesn't pollute the error log.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public ResponseEntity<Void> handleClientDisconnect(AsyncRequestNotUsableException ex) {
        log.info("Client disconnected before response was fully sent: {}", ex.getMessage());
        return null;
    }

    // ─── 500 Internal Server Error ────────────────────────────────────────────

    /**
     * Catch-all for any unexpected exception not handled by the above.
     *
     * <p><strong>Security note:</strong> The exception message is NOT included
     * in the response — it may contain sensitive info (DB details, file paths).
     * The full exception IS logged server-side with a stack trace for debugging.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleGeneric(Exception ex) {
        // Log with full stack trace server-side for debugging
        log.error("Unexpected error: {}", ex.getMessage(), ex);
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(Map.of(
                "error",   "INTERNAL_ERROR",
                "message", "An unexpected error occurred. Please try again later."
            ));
    }
}
