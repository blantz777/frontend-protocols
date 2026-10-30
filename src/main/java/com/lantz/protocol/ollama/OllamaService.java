package com.lantz.protocol.ollama;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.mcpserver.config.McpToolProvider;
import com.lantz.protocol.interfaces.DispatchService;
import com.lantz.protocol.interfaces.LocalConfig;
import com.lantz.protocol.interfaces.ProgressContext;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.ProtocolUtils;
import com.lantz.protocol.utils.SessionIdExtractor;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Business logic for the Ollama API wire format.
 *
 * <p>Handles the full Ollama protocol surface exposed by {@link OllamaController}:
 *
 * <ul>
 *   <li>{@code POST /api/chat} — streaming and non-streaming NDJSON chat; includes MCP tool
 *       detection and keepalive-ping infrastructure
 *   <li>{@code POST /api/generate} — text-generation endpoint used by the Ollama CLI
 *   <li>{@code GET /api/tags} — returns the cluster's model catalogue in Ollama format
 *   <li>{@code GET /api/version} — server version handshake
 *   <li>{@code GET /api/ps} — running-models stub (returns empty list)
 *   <li>{@code POST /api/show} — model metadata stub
 *   <li>{@code POST /api/me} — auth stub (returns empty object)
 * </ul>
 *
 * <p>{@link OllamaController} is a thin HTTP delegate; all logic lives here.
 */
@Service
public class OllamaService {

  @Value("${ollama.fallback-category:}")
  private String ollamaFallbackCategory;

  private final DispatchService dispatch;
  private final DispatchService clusterService;
  private final FormatAdapter adapter;
  private final SessionIdExtractor sessionIdExtractor;
  private final LocalConfig localConfig;
  private final ProtocolUtils protocolUtils;
  private final McpToolProvider mcpTools;
  private final ObjectMapper mapper = new ObjectMapper();
  private static final Logger log = LoggerFactory.getLogger(OllamaService.class);

  /**
   * Creates an {@code OllamaService} with all required collaborators.
   *
   * @param dispatch the cluster router
   * @param clusterService the cluster router used for specialist-category routing
   * @param adapter wire-format translation utility
   * @param sessionIdExtractor per-client session ID strategy
   * @param localConfig deployment-specific configuration
   * @param protocolUtils shared streaming and MCP tool helpers
   * @param mcpTools MCP tool provider for tool detection and dispatch
   */
  public OllamaService(
      DispatchService dispatch,
      DispatchService clusterService,
      FormatAdapter adapter,
      SessionIdExtractor sessionIdExtractor,
      LocalConfig localConfig,
      ProtocolUtils protocolUtils,
      McpToolProvider mcpTools) {
    this.dispatch = dispatch;
    this.clusterService = clusterService;
    this.adapter = adapter;
    this.sessionIdExtractor = sessionIdExtractor;
    this.localConfig = localConfig;
    this.protocolUtils = protocolUtils;
    this.mcpTools = mcpTools;
  }

  // ── Entry points ──────────────────────────────────────────────────────────

  /**
   * Handles {@code POST /api/chat}.
   *
   * <p>Response is always {@code application/x-ndjson} regardless of the {@code stream} flag — the
   * Ollama CLI sets {@code Accept: application/x-ndjson} unconditionally.
   *
   * <p>Processing order:
   *
   * <ol>
   *   <li>MCP tool detection — if the prompt matches a tool predicate, the tool is executed in a
   *       background thread and the result is streamed back as NDJSON.
   *   <li>Non-streaming dispatch — a single NDJSON line with {@code done:true}.
   *   <li>Streaming dispatch — token-by-token from {@link ProtocolUtils#ollamaStream}.
   * </ol>
   *
   * @param body the parsed JSON request body
   * @param req the incoming HTTP request (used for session ID extraction)
   * @param res the HTTP response (used to set the content-type header)
   * @return a {@link StreamingResponseBody} that writes NDJSON to the response output stream
   */
  public Object handleChat(
      JsonNode body, HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res) {
    String prompt = adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA);
    String model = adapter.extractModel(body);
    String convId = adapter.extractConversationId(body);
    String rawSessionId = sessionIdExtractor.extract(req, convId, null);
    String sessionId = (rawSessionId != null) ? rawSessionId : UUID.randomUUID().toString();
    boolean stream = body.path("stream").asBoolean(false);
    com.fasterxml.jackson.databind.node.ArrayNode messages =
        body.path("messages").isArray()
            ? (com.fasterxml.jackson.databind.node.ArrayNode) body.path("messages")
            : mapper.createArrayNode();

    // Always respond as NDJSON — the CLI sends Accept: application/x-ndjson regardless of stream
    // flag.
    res.setContentType("application/x-ndjson");

    // ── MCP tool detection ────────────────────────────────────────────────
    log.info("OllamaService.handleChat: prompt='{}' messages.size={}", prompt, messages.size());
    String detectedTool = mcpTools.findMcpTool(prompt);
    if (detectedTool == null) {
      detectedTool = findMcpToolInMessageHistory(prompt, messages);
    }
    log.info("OllamaService.handleChat: detectedTool={}", detectedTool);
    final String toolName = detectedTool;
    if (toolName != null) {
      return (StreamingResponseBody)
          out -> {
            try {
              ObjectNode args =
                  protocolUtils.buildToolArguments(mapper, mcpTools, toolName, prompt);

              // Bind a progress sink before invoking the tool so that long-running
              // implementations (e.g. review_directory) can emit per-chunk status
              // messages back to the client while waiting.
              //
              // The tool MUST run on this thread (not in supplyAsync) so the
              // ThreadLocal is visible inside dispatchToolCall().  StreamingResponseBody
              // already runs on a dedicated async thread, so blocking here is safe.
              ProgressContext.set(
                  progressMsg -> {
                    try {
                      ObjectNode msg =
                          mapper
                              .createObjectNode()
                              .put("role", "assistant")
                              .put("content", progressMsg);
                      ObjectNode chunk =
                          mapper
                              .createObjectNode()
                              .put("model", model)
                              .put("created_at", Instant.now().toString())
                              .put("done", false);
                      chunk.set("message", msg);
                      out.write(
                          (mapper.writeValueAsString(chunk) + "\n")
                              .getBytes(StandardCharsets.UTF_8));
                      out.flush();
                    } catch (Exception ignored) {
                      /* best-effort */
                    }
                  });

              // Run the tool synchronously on this StreamingResponseBody thread so the
              // ProgressContext ThreadLocal is visible inside dispatchToolCall().
              // Checked exceptions are wrapped as RuntimeException for the outer catch.
              ArrayNode resultArray;
              try {
                resultArray = mcpTools.dispatchToolCall(toolName, args, sessionId);
              } catch (Exception e) {
                throw new RuntimeException(e);
              } finally {
                ProgressContext.clear();
              }

              String toolText = protocolUtils.extractTextFromToolResult(resultArray);

              if (toolText.contains("Image generated successfully")) {
                // Extract and display the URL directly — do not narrate, since
                // qwen2.5:7b has no way to see the image and will hallucinate a description.
                String url = "";
                for (String line : toolText.split("\n")) {
                  if (line.startsWith("URL:")) {
                    url = line.substring(4).strip();
                    break;
                  }
                }
                String display =
                    url.isBlank() ? toolText : "Image generated successfully.\nView it at: " + url;
                ObjectNode msg =
                    mapper.createObjectNode().put("role", "assistant").put("content", display);
                ObjectNode chunk =
                    mapper
                        .createObjectNode()
                        .put("model", model)
                        .put("created_at", Instant.now().toString())
                        .put("done", false);
                chunk.set("message", msg);
                out.write(
                    (mapper.writeValueAsString(chunk) + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
              } else {
                String narration =
                    "The following information was retrieved:\n\n"
                        + toolText
                        + "\n\nPlease provide a concise, conversational response based on this data.";
                StringBuilder narrationAccumulator = new StringBuilder();
                protocolUtils.ollamaStream(
                    narration,
                    (text, done) -> {
                      if (!done && !text.isEmpty()) {
                        narrationAccumulator.append(text);
                        ObjectNode msg =
                            mapper.createObjectNode().put("role", "assistant").put("content", text);
                        ObjectNode chunk =
                            mapper
                                .createObjectNode()
                                .put("model", model)
                                .put("created_at", Instant.now().toString())
                                .put("done", false);
                        chunk.set("message", msg);
                        out.write(
                            (mapper.writeValueAsString(chunk) + "\n")
                                .getBytes(StandardCharsets.UTF_8));
                        out.flush();
                      }
                    });
                dispatch.recordToMemory(prompt, narrationAccumulator.toString(), sessionId);
              }
            } catch (Exception e) {
              // best-effort; fall through to done marker
            }
            ObjectNode doneMsg =
                mapper.createObjectNode().put("role", "assistant").put("content", "");
            ObjectNode done =
                mapper
                    .createObjectNode()
                    .put("model", model)
                    .put("created_at", Instant.now().toString())
                    .put("done", true)
                    .put("done_reason", "stop");
            done.set("message", doneMsg);
            out.write((mapper.writeValueAsString(done) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
          };
    }

    if (!stream) {
      // Non-streaming: single NDJSON line with the complete response and done:true
      return (StreamingResponseBody)
          out -> {
            String response = dispatch.dispatch(prompt, model, sessionId);
            ObjectNode msg =
                mapper.createObjectNode().put("role", "assistant").put("content", response);
            ObjectNode done =
                mapper
                    .createObjectNode()
                    .put("model", model)
                    .put("created_at", Instant.now().toString())
                    .put("done", true)
                    .put("done_reason", "stop");
            done.set("message", msg);
            out.write((mapper.writeValueAsString(done) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
          };
    }

    // Streaming: NDJSON — each chunk is
    // {"message":{"role":"assistant","content":"..."},"done":false}
    // Specialist routes write one NDJSON chunk per piece streamByCategory hands over: a route that
    // streams (rag) shows its answer as it is written, the others arrive as a single chunk.
    String specialistCategory = clusterService.resolveStreamingCategory(model, prompt);
    if (specialistCategory != null) {
      return chunkedResponse(
          model,
          emit -> clusterService.streamByCategory(specialistCategory, sessionId, prompt, emit));
    }

    // fast / auto / a model on the fast node: stream it live (below). A known model on another
    // node goes through normal dispatch. Only an unrecognised model — a client that can't choose
    // one, e.g. Reins — gets the configured fallback category.
    Optional<String> fastModel = clusterService.fastStreamModel(model);
    if (fastModel.isEmpty() && clusterService.isKnownModel(model)) {
      return singleChunkResponse(model, () -> dispatch.dispatch(prompt, model, sessionId));
    }
    if (fastModel.isEmpty()
        && ollamaFallbackCategory != null
        && !ollamaFallbackCategory.isBlank()) {
      final String fallback = ollamaFallbackCategory;
      return singleChunkResponse(
          model, () -> clusterService.routeByCategory(fallback, sessionId, prompt));
    }
    final String streamModel = fastModel.orElse(model);

    // Pass the full messages array so the model retains conversation history.
    res.setContentType("application/x-ndjson");
    return (StreamingResponseBody)
        out -> {
          try {
            protocolUtils.ollamaStream(
                messages,
                streamModel,
                (text, done) -> {
                  if (!done && !text.isEmpty()) {
                    ObjectNode message =
                        mapper.createObjectNode().put("role", "assistant").put("content", text);
                    ObjectNode chunk =
                        mapper
                            .createObjectNode()
                            .put("model", model)
                            .put("created_at", Instant.now().toString())
                            .put("done", false);
                    chunk.set("message", message);
                    out.write(
                        (mapper.writeValueAsString(chunk) + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                  }
                });
          } catch (Exception e) {
            // best-effort; fall through to done marker
          }
          ObjectNode doneMsg =
              mapper.createObjectNode().put("role", "assistant").put("content", "");
          ObjectNode done =
              mapper
                  .createObjectNode()
                  .put("model", model)
                  .put("created_at", Instant.now().toString())
                  .put("done", true)
                  .put("done_reason", "stop");
          done.set("message", doneMsg);
          out.write((mapper.writeValueAsString(done) + "\n").getBytes(StandardCharsets.UTF_8));
          out.flush();
        };
  }

  /**
   * Runs {@code responder} on the response thread and writes its result as one NDJSON content chunk
   * followed by the {@code done} marker — used for routes that answer synchronously.
   *
   * @param model the model name echoed back in each NDJSON line
   * @param responder produces the complete response text
   * @return a streaming body writing the two NDJSON lines
   */
  private StreamingResponseBody singleChunkResponse(String model, Supplier<String> responder) {
    return chunkedResponse(model, emit -> emit.accept(responder.get()));
  }

  /**
   * NDJSON response with one {@code done:false} chunk per piece {@code producer} emits (empty
   * pieces skipped, each flushed right away), then the {@code done:true} line.
   */
  private StreamingResponseBody chunkedResponse(String model, Consumer<Consumer<String>> producer) {
    return out -> {
      producer.accept(
          text -> {
            if (text == null || text.isEmpty()) return;
            ObjectNode msg =
                mapper.createObjectNode().put("role", "assistant").put("content", text);
            ObjectNode chunk =
                mapper
                    .createObjectNode()
                    .put("model", model)
                    .put("created_at", Instant.now().toString())
                    .put("done", false);
            chunk.set("message", msg);
            try {
              out.write((mapper.writeValueAsString(chunk) + "\n").getBytes(StandardCharsets.UTF_8));
              out.flush();
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          });
      ObjectNode doneMsg = mapper.createObjectNode().put("role", "assistant").put("content", "");
      ObjectNode done =
          mapper
              .createObjectNode()
              .put("model", model)
              .put("created_at", Instant.now().toString())
              .put("done", true)
              .put("done_reason", "stop");
      done.set("message", doneMsg);
      out.write((mapper.writeValueAsString(done) + "\n").getBytes(StandardCharsets.UTF_8));
      out.flush();
    };
  }

  /**
   * Returns an empty user object for {@code POST /api/me} (auth endpoint used by interactive mode).
   *
   * @return an empty JSON object
   */
  public ResponseEntity<ObjectNode> handleMe() {
    return ResponseEntity.ok(mapper.createObjectNode());
  }

  /**
   * Handles {@code POST /api/generate} — the Ollama text-generation endpoint used by the CLI chat
   * mode. Returns NDJSON (one JSON object per line) when streaming. Each chunk is {@code
   * {"model":"...","created_at":"...","response":"...","done":false}}, with a final line where
   * {@code "done": true}.
   *
   * @param body the request body containing {@code model}, {@code prompt}, and {@code stream}
   * @param res the HTTP response used to set {@code Content-Type} for NDJSON streams
   * @return a streaming {@code StreamingResponseBody} or a single-shot {@code ResponseEntity}
   */
  public Object handleGenerate(JsonNode body, jakarta.servlet.http.HttpServletResponse res) {
    String model = body.path("model").asText("");
    String prompt = body.path("prompt").asText("");
    boolean stream = body.path("stream").asBoolean(true);
    String sid = UUID.randomUUID().toString();

    if (!stream) {
      String response = dispatch.dispatch(prompt, model, sid);
      ObjectNode result =
          mapper
              .createObjectNode()
              .put("model", model)
              .put("created_at", Instant.now().toString())
              .put("response", response)
              .put("done", true)
              .put("done_reason", "stop");
      return ResponseEntity.ok(result);
    }

    // Return StreamingResponseBody directly (not wrapped in ResponseEntity) so Spring's
    // StreamingResponseBodyReturnValueHandler picks it up; set Content-Type on the response.
    res.setContentType("application/x-ndjson");
    return (StreamingResponseBody)
        out -> {
          try {
            protocolUtils.ollamaStream(
                prompt,
                (text, done) -> {
                  if (!done && !text.isEmpty()) {
                    ObjectNode chunk =
                        mapper
                            .createObjectNode()
                            .put("model", model)
                            .put("created_at", Instant.now().toString())
                            .put("response", text)
                            .put("done", false);
                    out.write(
                        (mapper.writeValueAsString(chunk) + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                  }
                });
          } catch (Exception e) {
            // best-effort; fall through to done marker
          }
          ObjectNode done =
              mapper
                  .createObjectNode()
                  .put("model", model)
                  .put("created_at", Instant.now().toString())
                  .put("response", "")
                  .put("done", true)
                  .put("done_reason", "stop");
          out.write((mapper.writeValueAsString(done) + "\n").getBytes(StandardCharsets.UTF_8));
          out.flush();
        };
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
    ObjectNode root = mapper.createObjectNode();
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
  public ResponseEntity<ObjectNode> handleShow(JsonNode body) {
    ObjectNode details =
        mapper
            .createObjectNode()
            .put("parent_model", "")
            .put("format", "")
            .put("family", "")
            .put("parameter_size", "")
            .put("quantization_level", "");
    details.putArray("families");

    ObjectNode root =
        mapper
            .createObjectNode()
            .put("license", "")
            .put("modelfile", "")
            .put("parameters", "")
            .put("template", "");
    root.set("details", details);
    return ResponseEntity.ok(root);
  }

  /**
   * Handles {@code GET /api/tags}.
   *
   * <p>Returns the cluster's model catalogue in Ollama {@code /api/tags} format so that OpenWebUI
   * and the Ollama CLI can enumerate available models. Each entry includes a 64-character
   * placeholder digest (the CLI slices {@code digest[:12]} for display and panics on an empty
   * string).
   *
   * @return an Ollama-format model-list response
   */
  public ResponseEntity<ObjectNode> handleModelTags() {
    ObjectNode root = mapper.createObjectNode();
    ArrayNode models = mapper.createArrayNode();
    String now = Instant.now().toString();
    for (String[] entry : localConfig.getModelsList()) {
      ObjectNode details =
          mapper
              .createObjectNode()
              .put("parent_model", "")
              .put("format", "")
              .put("family", "")
              .put("parameter_size", "")
              .put("quantization_level", "");
      details.putArray("families"); // empty array, not null

      // digest must be ≥ 12 chars — the CLI slices [:12] for display and panics on "".
      // Use a deterministic placeholder (64 zeros, SHA256-length) for routing aliases
      // that don't correspond to actual Ollama model files.
      ObjectNode model = mapper.createObjectNode();
      model
          .put("name", entry[0])
          .put("model", entry[0])
          .put("modified_at", now)
          .put("size", 0L)
          .put("digest", "0".repeat(64));
      model.set("details", details);
      models.add(model);
    }
    root.set("models", models);
    return ResponseEntity.ok(root);
  }

  /**
   * Tries to match an MCP tool using the prior user message from the client-supplied message
   * history. Covers follow-up prompts like "what about in Tampa?" after a prior weather exchange —
   * the bare prompt has no tool keywords, but combined with the prior user turn it matches.
   */
  private String findMcpToolInMessageHistory(
      String prompt, com.fasterxml.jackson.databind.node.ArrayNode messages) {
    // Walk backwards to find the most recent prior user turn
    for (int i = messages.size() - 2; i >= 0; i--) {
      JsonNode msg = messages.get(i);
      String role = msg.path("role").asText("");
      if ("user".equals(role)) {
        String priorText = msg.path("content").asText("");
        log.info("findMcpToolInMessageHistory: i={} role={} priorText='{}'", i, role, priorText);
        if (!priorText.isBlank()) {
          String combined = priorText + "\n" + prompt;
          String toolName = mcpTools.findMcpTool(combined);
          log.info("findMcpToolInMessageHistory: combined='{}' → tool={}", combined, toolName);
          if (toolName != null) {
            return toolName;
          }
        }
        break;
      }
    }
    return null;
  }
}
