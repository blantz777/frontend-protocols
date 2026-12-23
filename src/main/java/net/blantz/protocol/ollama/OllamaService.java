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
package net.blantz.protocol.ollama;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatTurn;
import net.blantz.protocol.backend.CompletionBackend;
import net.blantz.protocol.backend.CompletionRequest;
import net.blantz.protocol.backend.EmbeddingBackend;
import net.blantz.protocol.backend.Embeddings;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.backend.Protocol;
import net.blantz.protocol.stream.Streams;
import net.blantz.protocol.tools.ClientToolCodec;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The Ollama API wire format exposed by {@link OllamaController}: {@code /api/chat} and {@code
 * /api/generate} decode into a {@link ChatRequest} for the {@link ChatBackend} and stream its
 * answer as NDJSON ({@link NdjsonWriter}); {@code /api/tags} lists the backend's models; the rest
 * are the stubs the Ollama CLI and OpenWebUI need for their handshakes.
 *
 * <p>When the application has a {@link CompletionBackend}, an {@code /api/generate} request with a
 * {@code suffix} (fill-in-the-middle autocomplete) or {@code raw: true} goes to it instead of the
 * chat backend; with an {@link EmbeddingBackend}, {@code /api/embed} and the older {@code
 * /api/embeddings} return vectors (else 404).
 *
 * <p>Ollama clients resend the whole conversation every turn, so a chat's earlier messages travel
 * as the request's authoritative history (images included).
 */
@Service
public class OllamaService {

  /** NDJSON, which the Ollama CLI expects even for a non-streaming chat. */
  static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

  private final ChatBackend backend;
  private final Optional<CompletionBackend> completions;
  private final Optional<EmbeddingBackend> embeddings;
  private final FormatAdapter adapter;
  private final SessionIdExtractor sessionIdExtractor;
  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates an {@code OllamaService}.
   *
   * @param backend answers the chats
   * @param adapter wire-format translation utility
   * @param sessionIdExtractor per-client session ID strategy
   */
  public OllamaService(
      final ChatBackend backend,
      final FormatAdapter adapter,
      final SessionIdExtractor sessionIdExtractor) {
    this(backend, Optional.empty(), Optional.empty(), adapter, sessionIdExtractor);
  }

  /**
   * Creates an {@code OllamaService} with the optional completion and embedding backends.
   *
   * @param backend answers the chats
   * @param completions answers FIM and raw {@code /api/generate} requests, if present
   * @param embeddings answers {@code /api/embed} and {@code /api/embeddings}, if present
   * @param adapter wire-format translation utility
   * @param sessionIdExtractor per-client session ID strategy
   */
  @Autowired
  public OllamaService(
      final ChatBackend backend,
      final Optional<CompletionBackend> completions,
      final Optional<EmbeddingBackend> embeddings,
      final FormatAdapter adapter,
      final SessionIdExtractor sessionIdExtractor) {
    this.backend = backend;
    this.completions = completions;
    this.embeddings = embeddings;
    this.adapter = adapter;
    this.sessionIdExtractor = sessionIdExtractor;
  }

  // ── Entry points ──────────────────────────────────────────────────────────

  /**
   * Handles {@code POST /api/chat}. The response is always {@code application/x-ndjson} — the
   * Ollama CLI sets {@code Accept: application/x-ndjson} whatever the {@code stream} flag says: one
   * {@code done:true} line when not streaming, else a line per piece then the {@code done} line.
   *
   * @param body the parsed JSON request body
   * @param req the incoming HTTP request (used for session ID extraction)
   * @param res the HTTP response (its content type is set for the stream)
   * @return a {@link StreamingResponseBody}, or the single-line {@link ResponseEntity}
   */
  public Object handleChat(
      final JsonNode body,
      final HttpServletRequest req,
      final jakarta.servlet.http.HttpServletResponse res) {
    final ChatRequest request = decodeChat(body, req);
    final String model = request.model();
    if (!request.stream()) {
      final Streams.Reply reply = Streams.collect(backend, request);
      final ObjectNode done = NdjsonWriter.chatDone(mapper, model, reply.text());
      if (reply.inputTokens() != null) done.put("prompt_eval_count", reply.inputTokens());
      if (reply.outputTokens() != null) done.put("eval_count", reply.outputTokens());
      if (!reply.toolCalls().isEmpty()) {
        ((ObjectNode) done.get("message"))
            .set("tool_calls", ClientToolCodec.ollamaToolCalls(reply.toolCalls()));
      }
      return ndjsonLine(done);
    }
    res.setContentType(NDJSON.toString());
    return Streams.ndjson(out -> new NdjsonWriter(out, mapper, model, false), backend, request);
  }

  /**
   * Handles {@code POST /api/generate} — the Ollama text-generation endpoint. Streams NDJSON {@code
   * {"model","created_at","response","done"}} lines by default; {@code "stream": false} returns one
   * JSON object.
   *
   * @param body the request body containing {@code model}, {@code prompt}, and {@code stream}
   * @param res the HTTP response used to set {@code Content-Type} for NDJSON streams
   * @return a {@code StreamingResponseBody} or a single-shot {@code ResponseEntity}
   */
  public Object handleGenerate(
      final JsonNode body, final jakarta.servlet.http.HttpServletResponse res) {
    final String model = body.path("model").asText("");
    if (completions.isPresent() && (body.has("suffix") || body.path("raw").asBoolean(false))) {
      return complete(completions.get(), decodeCompletion(body), res);
    }
    final ChatRequest request =
        ChatRequest.builder(Protocol.OLLAMA, body.path("prompt").asText(""))
            .model(model)
            .sessionId(UUID.randomUUID().toString())
            .stream(body.path("stream").asBoolean(true))
            .rawBody(body)
            .build();
    if (!request.stream()) {
      return generated(model, Streams.collect(backend, request).text());
    }
    // Return StreamingResponseBody directly (not wrapped in ResponseEntity) so Spring's
    // StreamingResponseBodyReturnValueHandler picks it up; set Content-Type on the response.
    res.setContentType(NDJSON.toString());
    return Streams.ndjson(out -> new NdjsonWriter(out, mapper, model, true), backend, request);
  }

  private Object complete(
      final CompletionBackend completion,
      final CompletionRequest request,
      final jakarta.servlet.http.HttpServletResponse res) {
    if (!request.stream()) {
      return generated(
          request.model(), Streams.collect(sink -> completion.complete(request, sink)).text());
    }
    res.setContentType(NDJSON.toString());
    return Streams.ndjson(
        out -> new NdjsonWriter(out, mapper, request.model(), true),
        sink -> completion.complete(request, sink));
  }

  private ResponseEntity<ObjectNode> generated(final String model, final String response) {
    return ResponseEntity.ok(
        mapper
            .createObjectNode()
            .put("model", model)
            .put("created_at", Instant.now().toString())
            .put("response", response)
            .put("done", true)
            .put("done_reason", "stop"));
  }

  /**
   * Decodes an {@code /api/generate} body for the completion backend: {@code prompt}, {@code
   * suffix}, {@code raw}, {@code stream} (default {@code true}) and the {@code num_predict}, {@code
   * temperature} and {@code stop} options.
   *
   * @param body the body
   * @return the request
   */
  CompletionRequest decodeCompletion(final JsonNode body) {
    final JsonNode options = body.path("options");
    final JsonNode suffix = body.get("suffix");
    final List<String> stop = new ArrayList<>();
    for (final JsonNode s : options.path("stop")) stop.add(s.asText());
    return new CompletionRequest(
        Protocol.OLLAMA,
        body.path("model").asText(""),
        body.path("prompt").asText(""),
        suffix == null || suffix.isNull() ? null : suffix.asText(),
        options.hasNonNull("num_predict") ? options.get("num_predict").asInt() : null,
        options.hasNonNull("temperature") ? options.get("temperature").asDouble() : null,
        stop,
        body.path("stream").asBoolean(true),
        body.path("raw").asBoolean(false));
  }

  /**
   * Handles {@code POST /api/embed}: {@code input} a string or an array of strings, answered with
   * {@code {"model", "embeddings": [[…]], "prompt_eval_count"}}.
   *
   * @param body the request body
   * @return the embeddings
   */
  public ResponseEntity<ObjectNode> handleEmbed(final JsonNode body) {
    final JsonNode input = body.path("input");
    final List<String> inputs = new ArrayList<>();
    if (input.isTextual()) inputs.add(input.asText());
    for (final JsonNode item : input) inputs.add(item.asText());
    if (inputs.isEmpty()) throw badRequest("'input' must be a non-empty string or array");
    final Embeddings result = embedder().embed(body.path("model").asText(""), inputs);
    final ObjectNode root = mapper.createObjectNode().put("model", result.model());
    final ArrayNode vectors = root.putArray("embeddings");
    for (final float[] vector : result.vectors()) vectors.add(values(vector));
    root.put("prompt_eval_count", result.promptTokens());
    return ResponseEntity.ok(root);
  }

  /**
   * Handles the older {@code POST /api/embeddings}: one {@code prompt}, answered with {@code
   * {"embedding": […]}}.
   *
   * @param body the request body
   * @return the embedding
   */
  public ResponseEntity<ObjectNode> handleEmbeddings(final JsonNode body) {
    final String prompt = body.path("prompt").asText("");
    if (prompt.isEmpty()) throw badRequest("'prompt' is required");
    final Embeddings result = embedder().embed(body.path("model").asText(""), List.of(prompt));
    final ObjectNode root = mapper.createObjectNode();
    root.set("embedding", values(result.vectors().get(0)));
    return ResponseEntity.ok(root);
  }

  private EmbeddingBackend embedder() {
    return embeddings.orElseThrow(
        () ->
            new ResponseStatusException(
                HttpStatus.NOT_FOUND, "This server has no embedding model"));
  }

  private ArrayNode values(final float... vector) {
    final ArrayNode values = mapper.createArrayNode();
    for (final float v : vector) values.add(v);
    return values;
  }

  private static ResponseStatusException badRequest(final String reason) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
  }

  /**
   * Decodes an {@code /api/chat} body: the last user message is the prompt (with its images), the
   * messages before it the history. The client's system messages are dropped — the backend applies
   * its own.
   *
   * @param body the body
   * @param req the HTTP request
   * @return the request
   */
  ChatRequest decodeChat(final JsonNode body, final HttpServletRequest req) {
    final JsonNode messages = body.path("messages");
    String sessionId = sessionIdExtractor.extract(req, adapter.extractConversationId(body), null);
    boolean derived = false;
    if (sessionId == null || sessionId.startsWith("ollama:")) {
      // No session from the client: key it by the conversation, not the machine (Ai-router#18).
      final String fromConversation =
          sessionIdExtractor.fromConversation(req, "ollama", firstUserMessage(messages));
      if (fromConversation != null) {
        sessionId = fromConversation;
        derived = true;
      }
    }
    int current = -1;
    for (int i = messages.size() - 1; i >= 0; i--) {
      if ("user".equals(messages.get(i).path("role").asText(""))) {
        current = i;
        break;
      }
    }
    final List<ChatTurn> history = new ArrayList<>();
    for (int i = 0; i < current; i++) {
      final JsonNode msg = messages.get(i);
      final String role = msg.path("role").asText("");
      if (!"system".equals(role)) {
        history.add(new ChatTurn(role, msg.path("content").asText(""), images(msg)));
      }
    }
    final ClientToolCodec.Decoded clientTools = ClientToolCodec.ollama(body);
    return ChatRequest.builder(
            Protocol.OLLAMA, adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA))
        .model(adapter.extractModel(body))
        .sessionId(sessionId != null ? sessionId : UUID.randomUUID().toString())
        .images(current >= 0 ? images(messages.get(current)) : List.of())
        // A derived session is keyed by the first message, so a new conversation that opens the
        // same way reuses it: its first turn's empty history clears it (as for OpenAI).
        .history(history, derived || !history.isEmpty())
        .stream(body.path("stream").asBoolean(false))
        .rawBody(body)
        .clientTools(clientTools.tools(), clientTools.messages())
        .build();
  }

  /** The text of the conversation's first user message, or {@code null} if none. */
  static @Nullable String firstUserMessage(final JsonNode messages) {
    for (final JsonNode msg : messages) {
      if ("user".equals(msg.path("role").asText(""))) return msg.path("content").asText("");
    }
    return null;
  }

  private static List<String> images(final JsonNode message) {
    final List<String> images = new ArrayList<>();
    for (final JsonNode image : message.path("images")) images.add(image.asText());
    return images;
  }

  private ResponseEntity<byte[]> ndjsonLine(final ObjectNode json) {
    try {
      return ResponseEntity.ok()
          .contentType(NDJSON)
          .body((mapper.writeValueAsString(json) + "\n").getBytes(StandardCharsets.UTF_8));
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  // ── Handshake stubs ───────────────────────────────────────────────────────

  /**
   * Returns an empty user object for {@code POST /api/me} (auth endpoint used by interactive mode).
   *
   * @return an empty JSON object
   */
  public ResponseEntity<ObjectNode> handleMe() {
    return ResponseEntity.ok(mapper.createObjectNode());
  }

  /**
   * Handles {@code GET /api/version}.
   *
   * <p>Returns a minimal version object to satisfy the Ollama CLI version handshake. The version
   * string is a placeholder; it is not used for feature detection.
   *
   * @return {@code {"version":"0.0.1"}}
   */
  public ResponseEntity<ObjectNode> handleVersion() {
    return ResponseEntity.ok(mapper.createObjectNode().put("version", "0.0.1"));
  }

  /**
   * Returns an empty running-model list for {@code GET /api/ps}.
   *
   * @return {@code {"models":[]}}
   */
  public ResponseEntity<ObjectNode> handlePs() {
    final ObjectNode root = mapper.createObjectNode();
    root.putArray("models");
    return ResponseEntity.ok(root);
  }

  /**
   * Returns minimal model metadata for {@code POST /api/show}. The Ollama CLI calls this for each
   * model during {@code ollama list} to populate size, digest, and details fields.
   *
   * @param body the request body containing the model name
   * @return a minimal model metadata response
   */
  public ResponseEntity<ObjectNode> handleShow(final JsonNode body) {
    final ObjectNode root =
        mapper
            .createObjectNode()
            .put("license", "")
            .put("modelfile", "")
            .put("parameters", "")
            .put("template", "");
    root.set("details", details());
    return ResponseEntity.ok(root);
  }

  /**
   * Handles {@code GET /api/tags}: the backend's models in Ollama format, so OpenWebUI and the
   * Ollama CLI can enumerate them. Each entry carries a 64-character placeholder digest (the CLI
   * slices {@code digest[:12]} for display and panics on an empty string).
   *
   * @return an Ollama-format model-list response
   */
  public ResponseEntity<ObjectNode> handleModelTags() {
    final ObjectNode root = mapper.createObjectNode();
    final ArrayNode models = root.putArray("models");
    final String now = Instant.now().toString();
    for (final ModelInfo entry : backend.models()) {
      final ObjectNode model = models.addObject();
      model
          .put("name", entry.id())
          .put("model", entry.id())
          .put("modified_at", now)
          .put("size", 0L)
          .put("digest", "0".repeat(64));
      model.set("details", details());
    }
    return ResponseEntity.ok(root);
  }

  private ObjectNode details() {
    final ObjectNode details =
        mapper
            .createObjectNode()
            .put("parent_model", "")
            .put("format", "")
            .put("family", "")
            .put("parameter_size", "")
            .put("quantization_level", "");
    details.putArray("families"); // empty array, not null
    return details;
  }
}
