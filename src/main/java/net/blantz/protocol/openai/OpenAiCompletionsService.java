/*
 * Copyright (C) 2026 Brian Lantz
 *
 * This library is free software: you can redistribute it and/or modify it under
 * the terms of the GNU Lesser General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option) any
 * later version.
 *
 * This library is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License for more
 * details.
 *
 * You should have received a copy of the GNU Lesser General Public License along
 * with this library. If not, see <https://www.gnu.org/licenses/>.
 */
package net.blantz.protocol.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.blantz.protocol.backend.CompletionBackend;
import net.blantz.protocol.backend.CompletionRequest;
import net.blantz.protocol.backend.EmbeddingBackend;
import net.blantz.protocol.backend.Embeddings;
import net.blantz.protocol.backend.Protocol;
import net.blantz.protocol.stream.Streams;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The OpenAI completions and embeddings wire formats exposed by {@link
 * OpenAiCompletionsController}: {@code POST /v1/completions} (code autocomplete — {@code prompt}
 * plus an optional {@code suffix} for fill-in-the-middle — streamed as {@code text_completion}
 * chunks or returned whole) decodes into a {@link CompletionRequest} for the {@link
 * CompletionBackend}; {@code POST /v1/embeddings} ({@code input} a string or an array of strings;
 * {@code encoding_format} {@code float} or {@code base64}, which the OpenAI SDKs ask for by
 * default) calls the {@link EmbeddingBackend}. Either endpoint answers 404 when the application has
 * no such backend.
 */
@Service
public class OpenAiCompletionsService {

  private final Optional<CompletionBackend> completions;
  private final Optional<EmbeddingBackend> embeddings;
  private final long streamTimeoutMs;
  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates the service.
   *
   * @param completions the completion backend, if the application has one
   * @param embeddings the embedding backend, if the application has one
   * @param streamTimeoutMs SSE emitter timeout ({@code wire.stream.timeout-ms})
   */
  @Autowired
  public OpenAiCompletionsService(
      final Optional<CompletionBackend> completions,
      final Optional<EmbeddingBackend> embeddings,
      @Value("${wire.stream.timeout-ms:600000}") final long streamTimeoutMs) {
    this.completions = completions;
    this.embeddings = embeddings;
    this.streamTimeoutMs = streamTimeoutMs;
  }

  // ── /v1/completions ───────────────────────────────────────────────────────

  /**
   * Handles {@code POST /v1/completions}.
   *
   * @param body the request body
   * @return the SSE emitter when streaming, else the {@code text_completion} body
   */
  public Object handleCompletions(final JsonNode body) {
    final CompletionBackend backend =
        completions.orElseThrow(() -> notFound("This server has no completion model"));
    final CompletionRequest request = decodeCompletion(body);
    if (request.stream()) {
      return Streams.sse(
          streamTimeoutMs,
          emitter ->
              new OpenAiCompletionSseWriter(emitter, mapper, request.model(), request.maxTokens()),
          sink -> backend.complete(request, sink));
    }
    final Streams.Reply reply = Streams.collect(sink -> backend.complete(request, sink));
    final int tokens =
        reply.outputTokens() != null ? reply.outputTokens() : reply.text().length() / 4;
    final ObjectNode root =
        completion(
            mapper,
            completionId(),
            Instant.now().getEpochSecond(),
            request.model(),
            reply.text(),
            finishReason(tokens, request.maxTokens()));
    root.putObject("usage")
        .put("prompt_tokens", 0)
        .put("completion_tokens", tokens)
        .put("total_tokens", tokens);
    return ResponseEntity.ok(root);
  }

  /**
   * Decodes a completions body. {@code prompt} may be a string or an array (its first string is
   * used — the clients that send arrays send one prompt); {@code stop} a string or an array.
   *
   * @param body the body
   * @return the request
   */
  CompletionRequest decodeCompletion(final JsonNode body) {
    final JsonNode prompt = body.path("prompt");
    final String text = prompt.isArray() ? prompt.path(0).asText("") : prompt.asText("");
    final JsonNode suffix = body.get("suffix");
    return new CompletionRequest(
        Protocol.OPENAI,
        body.path("model").asText(""),
        text,
        suffix == null || suffix.isNull() ? null : suffix.asText(),
        body.hasNonNull("max_tokens") ? body.get("max_tokens").asInt() : null,
        body.hasNonNull("temperature") ? body.get("temperature").asDouble() : null,
        strings(body.path("stop")),
        body.path("stream").asBoolean(false),
        false);
  }

  /**
   * One {@code text_completion} object (a stream chunk, or the whole non-streamed answer).
   *
   * @param mapper JSON mapper
   * @param id the completion id
   * @param created creation time, epoch seconds
   * @param model the model
   * @param text the text
   * @param finishReason {@code stop}/{@code length}, or {@code null} mid-stream
   * @return the object
   */
  static ObjectNode completion(
      final ObjectMapper mapper,
      final String id,
      final long created,
      final String model,
      final String text,
      final @Nullable String finishReason) {
    final ObjectNode choice = mapper.createObjectNode().put("text", text).put("index", 0);
    choice.putNull("logprobs");
    choice.put("finish_reason", finishReason); // null → JSON null mid-stream
    final ObjectNode root =
        mapper
            .createObjectNode()
            .put("id", id)
            .put("object", "text_completion")
            .put("created", created)
            .put("model", model);
    root.putArray("choices").add(choice);
    return root;
  }

  /**
   * {@code length} when the completion used its whole token budget, else {@code stop}.
   *
   * @param outputTokens the tokens generated
   * @param maxTokens the budget, or {@code null}
   * @return the finish reason
   */
  static String finishReason(final int outputTokens, final @Nullable Integer maxTokens) {
    return maxTokens != null && outputTokens >= maxTokens ? "length" : "stop";
  }

  /**
   * A new completion id.
   *
   * @return {@code cmpl-} and 24 hex characters
   */
  static String completionId() {
    return "cmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
  }

  // ── /v1/embeddings ────────────────────────────────────────────────────────

  /**
   * Handles {@code POST /v1/embeddings}.
   *
   * @param body the request body
   * @return the {@code list} of {@code embedding} objects
   */
  public ResponseEntity<ObjectNode> handleEmbeddings(final JsonNode body) {
    final EmbeddingBackend backend =
        embeddings.orElseThrow(() -> notFound("This server has no embedding model"));
    final List<String> inputs = inputs(body.path("input"));
    final boolean base64 = "base64".equals(body.path("encoding_format").asText("float"));
    final Embeddings result = backend.embed(body.path("model").asText(""), inputs);

    final ObjectNode root = mapper.createObjectNode().put("object", "list");
    final ArrayNode data = root.putArray("data");
    for (int i = 0; i < result.vectors().size(); i++) {
      final ObjectNode item = data.addObject().put("object", "embedding").put("index", i);
      final float[] vector = result.vectors().get(i);
      if (base64) {
        item.put("embedding", base64(vector));
      } else {
        final ArrayNode values = item.putArray("embedding");
        for (final float v : vector) values.add(v);
      }
    }
    root.put("model", result.model());
    root.putObject("usage")
        .put("prompt_tokens", result.promptTokens())
        .put("total_tokens", result.promptTokens());
    return ResponseEntity.ok(root);
  }

  /**
   * The texts to embed: a string, or an array of strings (token arrays are not supported).
   *
   * @param input the {@code input} field
   * @return the texts, never empty
   * @throws ResponseStatusException 400 for a missing, empty or non-text input
   */
  static List<String> inputs(final JsonNode input) {
    final List<String> texts = new ArrayList<>();
    if (input.isTextual()) {
      texts.add(input.asText());
    } else if (input.isArray()) {
      for (final JsonNode item : input) {
        if (!item.isTextual()) {
          throw badRequest("'input' must be a string or an array of strings");
        }
        texts.add(item.asText());
      }
    }
    if (texts.isEmpty()) throw badRequest("'input' must be a non-empty string or array");
    return texts;
  }

  /** Little-endian float32s, base64-encoded — what the OpenAI SDKs decode. */
  private static String base64(final float... vector) {
    final ByteBuffer bytes = ByteBuffer.allocate(vector.length * 4).order(ByteOrder.LITTLE_ENDIAN);
    for (final float v : vector) bytes.putFloat(v);
    return Base64.getEncoder().encodeToString(bytes.array());
  }

  private static List<String> strings(final JsonNode node) {
    final List<String> out = new ArrayList<>();
    if (node.isTextual()) out.add(node.asText());
    for (final JsonNode item : node) {
      if (item.isTextual()) out.add(item.asText());
    }
    return out;
  }

  private static ResponseStatusException notFound(final String reason) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, reason);
  }

  private static ResponseStatusException badRequest(final String reason) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
  }
}
