package com.learn.catalog.exception;

/**
 * Thrown when a requested resource does not exist in the database.
 *
 * <p>Handled by {@link GlobalExceptionHandler} which maps it to HTTP 404.
 *
 * <p>Usage examples:
 * <pre>
 *   throw new NotFoundException("Product not found: " + id);
 * </pre>
 *
 * <p>Why {@code RuntimeException}?
 * Unchecked exceptions don't force callers to declare or handle them.
 * This keeps service method signatures clean — "not found" is an
 * exceptional flow, not a normal return path.
 */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }
}
