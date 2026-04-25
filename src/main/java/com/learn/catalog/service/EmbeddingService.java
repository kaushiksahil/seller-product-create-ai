package com.learn.catalog.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.util.StringUtils;

import java.net.MalformedURLException;
import java.net.URL;

/**
 * Service responsible for converting text and images into vector embeddings.
 *
 * <p>
 * <strong>Why embeddings?</strong> Embeddings are numerical representations
 * (arrays of floats) that capture the semantic meaning of text or images.
 * Similar items have vectors close to each other in the embedding space. This
 * enables semantic search: "find products similar in meaning to this
 * description", even without exact keyword matches.
 *
 * <p>
 * <strong>Model:</strong> OpenAI's {@code text-embedding-3-small} configured in
 * {@code application.yml} with {@code dimensions=1024}. Spring AI passes this
 * to OpenAI automatically, returning 1024-dim vectors instead of the native
 * 1536.
 *
 * <p>
 * <strong>Image embedding trick:</strong> We don't use a separate image
 * embedding model. Instead, we use GPT-4o Vision to describe the image in
 * natural language, then embed that description with the text embedding model.
 * This is simpler, avoids a second model, and works well because product images
 * are usually described well in text.
 *
 * <p>
 * Dependencies auto-configured by Spring AI:
 * <ul>
 * <li>{@link EmbeddingModel} — backed by OpenAI text-embedding-3-small</li>
 * <li>{@link ChatClient.Builder} — backed by GPT-4o for vision tasks</li>
 * </ul>
 */
@Slf4j
@Service
public class EmbeddingService {

	private final EmbeddingModel embeddingModel;
	private final ChatClient chatClient;

	/**
	 * Constructor injection. We inject {@link ChatClient.Builder} (not
	 * {@link ChatClient} directly) because Spring AI auto-configures the builder as
	 * a bean. We call {@code .build()} once to get a reusable {@link ChatClient}
	 * instance for this service.
	 */
	public EmbeddingService(EmbeddingModel embeddingModel, ChatClient.Builder chatClientBuilder) {
		this.embeddingModel = embeddingModel;
		this.chatClient = chatClientBuilder.build();
	}

	// ─── Text Embedding ──────────────────────────────────────────────────────

	/**
	 * Generates a 1024-dimensional embedding vector for the given text.
	 *
	 * <p>
	 * The text is sent to OpenAI's text-embedding-3-small API. The returned
	 * {@code float[]} has length 1024 (set via {@code dimensions=1024} in
	 * application.yml).
	 *
	 * <p>
	 * To avoid flooding logs with large text, only the first 100 characters are
	 * logged at DEBUG level.
	 *
	 * @param text the text to embed — must be non-null and non-blank
	 * @return a 1024-element float array representing the text's semantic meaning
	 * @throws IllegalArgumentException if text is null or blank
	 */
	public float[] generateTextEmbedding(String text) {
		if (!StringUtils.hasText(text)) {
			throw new IllegalArgumentException(
					"Cannot embed empty or null text — provide at least a product name or description");
		}

		// Log only first 100 chars to keep debug output readable
		String preview = text.length() > 100 ? text.substring(0, 100) + "..." : text;
		log.debug("Generating text embedding for: '{}'", preview);

		long startMs = System.currentTimeMillis();

		// EmbeddingModel.embed(String) calls the OpenAI Embeddings API and returns
		// float[]
		float[] embedding = embeddingModel.embed(text);

		log.debug("Text embedding done in {}ms — dims={}", System.currentTimeMillis() - startMs, embedding.length);
		return embedding;
	}

	// ─── Image Embedding ─────────────────────────────────────────────────────

	/**
	 * Generates a 1024-dimensional embedding for a product image URL.
	 *
	 * <p>
	 * <strong>Two-step trick:</strong>
	 * <ol>
	 * <li>GPT-4o Vision reads the image URL and writes a 2-3 sentence description
	 * (what it is, color, material, style).</li>
	 * <li>We embed that text description using text-embedding-3-small.</li>
	 * </ol>
	 *
	 * <p>
	 * Result: the embedding captures the visual and stylistic properties of the
	 * image in a way that's comparable to text embeddings — enabling cross-modal
	 * search ("find products that LOOK like this image").
	 *
	 * <p>
	 * Note: This method makes TWO external API calls (vision + embedding). Latency
	 * is higher than text-only embedding.
	 *
	 * @param imageUrl publicly accessible image URL (JPEG, PNG, WebP supported by
	 *                 GPT-4o)
	 * @return a 1024-element float array encoding the image's visual semantics
	 * @throws IllegalArgumentException if imageUrl is null, blank, or malformed
	 */
	public String generateImageDescription(String imageUrl) {
		if (!StringUtils.hasText(imageUrl)) {
			throw new IllegalArgumentException("Cannot generate image embedding for null/empty URL");
		}

		log.debug("Generating image embedding via GPT-4o Vision for: '{}'", imageUrl);

		try {
			// ── Step 1: GPT-4o describes the image ──────────────────────────
			// Pass a java.net.URL so Spring AI sends the URL string as an image_url
			// content block to OpenAI. OpenAI then fetches and decodes the image
			// server-side in the correct format.
			// Contrast with UrlResource: that downloads bytes locally and base64-encodes
			// them with whatever MIME type we specify — causing decode failures for
			// WebP/PNG.
			URL imageUrlObj = new URL(imageUrl);
			MimeType mimeType = detectMimeType(imageUrl);

			String description = chatClient.prompt()
					.user(u -> u.text(
							"Describe this product image in 2-3 sentences: " + "what it is, color, material, style.")
							.media(mimeType, imageUrlObj))
					.call().content();

			return description;

		} catch (MalformedURLException e) {
			throw new IllegalArgumentException("Invalid image URL format: " + imageUrl, e);
		}
	}

	public float[] generateImageEmbedding(String imageUrl, String imageDescription) {
		long startMs = System.currentTimeMillis();
		log.debug("Vision description: '{}'",
				imageDescription.length() > 100 ? imageDescription.substring(0, 100) + "..." : imageDescription);

		float[] embedding = generateTextEmbedding(imageUrl);

		log.debug("Image embedding done in {}ms (vision + embed)", System.currentTimeMillis() - startMs);
		return embedding;
	}

	// ─── Private Helpers ─────────────────────────────────────────────────────

	/**
	 * Infers the image MIME type from the URL file extension. Falls back to
	 * {@code image/jpeg} if the extension is absent or unrecognised.
	 *
	 * <p>
	 * GPT-4o Vision accepts JPEG, PNG, GIF, and WebP. Sending the correct MIME type
	 * ensures OpenAI decodes the image in the right format.
	 */
	private MimeType detectMimeType(String imageUrl) {
		try {
			String path = new URL(imageUrl).getPath().toLowerCase();
			if (path.endsWith(".webp"))
				return MimeType.valueOf("image/webp");
			if (path.endsWith(".png"))
				return MimeTypeUtils.IMAGE_PNG;
			if (path.endsWith(".gif"))
				return MimeTypeUtils.IMAGE_GIF;
		} catch (MalformedURLException ignored) {
		}
		return MimeTypeUtils.IMAGE_JPEG; // safe default for .jpg / .jpeg / unknown
	}
}
