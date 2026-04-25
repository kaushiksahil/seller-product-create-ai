package com.learn.catalog.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Validates and parses the CSV uploaded to {@code POST /api/ai/bulk-suggest}.
 *
 * <p><strong>Strict contract (per product requirement):</strong>
 * <ul>
 *   <li>File must have a {@code .csv} extension.</li>
 *   <li>File must contain exactly one column named {@code productimages}.</li>
 *   <li>Each subsequent row is a single image URL; blank rows are skipped.</li>
 * </ul>
 *
 * <p>Every validation failure throws {@link IllegalArgumentException} with a
 * human-readable message — {@code GlobalExceptionHandler} maps this to HTTP 400.
 */
@Slf4j
@Service
public class CsvProductImageParser {

    private static final String REQUIRED_COLUMN = "productimages";

    /** UTF-8 byte-order-mark that Excel often prepends to CSV files. */
    private static final String BOM = "\uFEFF";

    /**
     * Validates the file and returns the list of image URLs (in CSV order).
     *
     * @param file multipart CSV upload
     * @return non-null list of URLs (blank rows already skipped); may be empty
     * @throws IllegalArgumentException on any validation failure
     */
    public List<String> parse(MultipartFile file) {
        validateFile(file);

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {

            String headerLine = readFirstNonEmptyLine(reader);
            if (headerLine == null) {
                throw new IllegalArgumentException("CSV file has no header row");
            }
            validateHeader(headerLine);

            List<String> urls = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    // Blank row — ignore per requirement
                    continue;
                }
                // Tolerate a single trailing comma (common Excel export artifact)
                if (trimmed.endsWith(",")) {
                    trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
                }
                if (trimmed.isEmpty()) {
                    continue;
                }
                urls.add(trimmed);
            }

            log.info("CSV parsed — {} URL row(s) collected", urls.size());
            return urls;

        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read CSV file: " + e.getMessage(), e);
        }
    }

    // ─── Private helpers ─────────────────────────────────────────────────────

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("CSV file is empty");
        }
        String filename = file.getOriginalFilename();
        if (!StringUtils.hasText(filename) || !filename.toLowerCase().endsWith(".csv")) {
            throw new IllegalArgumentException(
                "Only CSV files are supported. Got: " + (StringUtils.hasText(filename) ? filename : "<no filename>"));
        }
    }

    private String readFirstNonEmptyLine(BufferedReader reader) throws IOException {
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.trim().isEmpty()) {
                return line;
            }
        }
        return null;
    }

    private void validateHeader(String headerLine) {
        // Strip UTF-8 BOM if present on the very first line
        if (headerLine.startsWith(BOM)) {
            headerLine = headerLine.substring(BOM.length());
        }

        String[] rawColumns = headerLine.split(",", -1);
        List<String> normalized = Arrays.stream(rawColumns)
                .map(String::trim)
                .map(String::toLowerCase)
                .toList();

        // Tolerate a single trailing empty cell (e.g. "productimages,")
        List<String> columns = new ArrayList<>(normalized);
        if (columns.size() > 1 && columns.get(columns.size() - 1).isEmpty()) {
            columns.remove(columns.size() - 1);
        }

        if (columns.size() != 1) {
            throw new IllegalArgumentException(
                "CSV must have exactly one column named '" + REQUIRED_COLUMN + "'. Got columns: " + columns);
        }

        String only = columns.get(0);
        if (only.isEmpty()) {
            throw new IllegalArgumentException("CSV header row is blank");
        }
        if (!REQUIRED_COLUMN.equals(only)) {
            throw new IllegalArgumentException(
                "CSV column must be named '" + REQUIRED_COLUMN + "'. Got: '" + only + "'");
        }
    }
}
