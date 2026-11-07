package com.lantz.protocol.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.protocol.interfaces.ChatTurn;
import com.lantz.protocol.interfaces.DispatchService;
import com.lantz.protocol.interfaces.LocalConfig;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.ProtocolUtils;
import com.lantz.protocol.utils.SessionIdExtractor;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Business logic for the OpenAI Chat Completions wire format.
 *
 * <p>Handles:
 *
 * <ul>
 *   <li>{@code POST /v1/chat/completions} — both streaming (SSE) and non-streaming paths.
 *       Specialist-category requests (plan/code/review/rag) are dispatched synchronously and
 *       wrapped as a single SSE payload; all other requests are streamed live from Ollama.
 *   <li>{@code GET /v1/models} — returns the cluster model catalogue in OpenAI list format.
 * </ul>
 *
 * <p>{@link OpenAiController} is a thin HTTP delegate; all logic lives here.
 */
@Service
public class OpenAiService {

  private final DispatchService dispatch;
  private final FormatAdapter adapter;
  private final SessionIdExtractor sessionIdExtractor;
  private final ProtocolUtils protocolUtils;
  private final LocalConfig localConfig;
  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates an {@code OpenAiService} with all required collaborators.
   *
   * @param dispatch the cluster router
   * @param protocolUtils shared streaming and MCP tool helpers
   * @param localConfig deployment-specific configuration
   * @param adapter wire-format translation utility
   * @param sessionIdExtractor per-client session ID strategy
   */
  public OpenAiService(
      DispatchService dispatch,
      ProtocolUtils protocolUtils,
      LocalConfig localConfig,
      FormatAdapter adapter,
      SessionIdExtractor sessionIdExtractor) {
    this.dispatch = dispatch;
    this.adapter = adapter;
    this.sessionIdExtractor = sessionIdExtractor;
    this.protocolUtils = protocolUtils;
    this.localConfig = localConfig;
  }

  // ── Entry points ──────────────────────────────────────────────────────────

  /**
   * Handles {@code POST /v1/chat/completions}.
   *
   * <p>Extracts the prompt, model hint, and session ID from the request, then either:
   *
   * <ul>
   *   <li>Dispatches to a specialist agent ({@code plan/code/review/rag}) and wraps the synchronous
   *       result as a single SSE event sequence if {@code stream=true}; or
   *   <li>Streams the response token-by-token from Ollama via SSE if the model maps to {@code
   *       "fast"} or is unknown; or
   *   <li>Returns a plain non-streaming {@link ResponseEntity} when {@code stream=false}.
   * </ul>
   *
   * @param body the parsed JSON request body
   * @param req the incoming HTTP request (used for session ID extraction)
   * @return a {@link ResponseEntity} for non-streaming, or an {@link SseEmitter} for streaming
   */
  public Object handleChatCompletions(JsonNode body, HttpServletRequest req) {
    String model = adapter.extractModel(body);

    // Multimodal requests (e.g. vision models with image_url content) cannot survive plain-text
    // prompt extraction below — give the router a chance to handle the raw body directly first.
    var rawPassthrough = dispatch.tryRawMultimodalPassthrough(body, model);
    if (rawPassthrough.isPresent()) {
      return ResponseEntity.ok(rawPassthrough.get());
    }

    String prompt = adapter.extractPrompt(body, FormatAdapter.Format.OPENAI);
    String convId = adapter.extractConversationId(body);
    String apiKey = req.getHeader("Authorization");
    String sessionId = sessionIdExtractor.extract(req, convId, apiKey);
    boolean derived = false;
    if (sessionId == null) {
      sessionId = sessionIdExtractor.fromConversation(req, firstUserMessage(body));
      derived = sessionId != null;
    }
    // A derived session is keyed by the conversation's first message, so a new conversation that
    // opens the same way reuses it: its first turn hands over an empty history, which clears it.
    List<ChatTurn> history = priorTurns(body);
    if (sessionId != null && (derived || !history.isEmpty())) {
      dispatch.useClientHistory(sessionId, history);
    }
    boolean stream = body.path("stream").asBoolean(false);

    // "That previous image, but instead..." follow-ups: Spock (and any other OpenAI-compatible
    // client) has no real LLM deciding tool arguments, but it does resend the full conversation
    // on every turn — so the prior "![Generated image](url)" reply is sitting right there in
    // `body`, just never read before now. When the current prompt refers back to an existing
    // image AND one was actually produced earlier in this conversation, force-route straight to
    // generate_image with the derived source URL via ProtocolUtils' edit marker, rather than
    // falling through to ordinary keyword tool-detection (which an edit-only phrasing like "make
    // the sky darker instead" likely wouldn't match anyway).
    String dispatchPrompt = prompt;
    String editImageUrl = detectPreviousImageEditUrl(body, prompt);
    if (editImageUrl != null) {
      dispatchPrompt = "[[EDIT_IMAGE_URL:" + editImageUrl + "]] " + prompt;
    } else if (dispatch.findMcpTool(prompt) == null) {
      // Context-aware tool detection: if the bare prompt has no tool keywords, scan backward
      // through the message history to find a prior user turn that does. The current prompt
      // goes first so extractLocation() reads the right (newest) city from line 1.
      String prior = extractPriorUserMessage(body);
      if (prior != null && dispatch.findMcpTool(prior + "\n" + prompt) != null) {
        dispatchPrompt = prior + "\n" + prompt;
      }
    }
    final String effectivePrompt = dispatchPrompt;

    if (stream) {
      String resolved = dispatch.resolveStreamingCategory(model, effectivePrompt, sessionId);
      // The fast stream goes straight to Ollama and would skip MCP tools ("what's the weather in
      // Boston?" answered from the model's weights). A tool match goes through dispatch instead,
      // which runs the tool first, as the Ollama-format and non-streaming paths already do.
      if (resolved == null && dispatch.findMcpTool(effectivePrompt) != null) resolved = "fast";
      final String category = resolved;
      if (category != null) {
        String sid = sid(sessionId);
        return sseEmitter(
            emitter -> streamSpecialistToOpenAiSse(category, sid, effectivePrompt, model, emitter));
      }
      ArrayNode conversation = conversation(history, effectivePrompt);
      return sseEmitter(emitter -> streamOllamaToOpenAiSse(conversation, model, emitter));
    }

    return ResponseEntity.ok(
        adapter.wrapOpenAi(dispatch.dispatch(effectivePrompt, model, sessionId), model));
  }

  /**
   * A demonstrative reference to an existing image — "that image", "the previous one", etc. —
   * deliberately narrow (requires both a demonstrative/ordinal word AND an image-ish noun) so an
   * unrelated fresh request phrased with "instead" or "change" doesn't false-positive into edit
   * mode just because some earlier image happens to exist in the conversation.
   */
  private static final Pattern IMAGE_REFERENCE_PHRASE =
      Pattern.compile(
          "\\b(that|this|the|previous|last)\\s+(image|picture|one)\\b", Pattern.CASE_INSENSITIVE);

  /** Matches the inline image Markdown ClusterService emits for a generate_image tool result. */
  private static final Pattern GENERATED_IMAGE_MARKDOWN =
      Pattern.compile("!\\[Generated image]\\((\\S+)\\)");

  /**
   * Returns the URL of the most recently generated image in this conversation if the current prompt
   * looks like a follow-up edit request referring to it, or {@code null} otherwise.
   *
   * @param body the full request body (its {@code messages} array is scanned)
   * @param prompt the current turn's prompt
   * @return the prior image's URL, or {@code null} if there's no referring phrase or no prior
   *     generated image to find
   */
  private String detectPreviousImageEditUrl(JsonNode body, String prompt) {
    if (!IMAGE_REFERENCE_PHRASE.matcher(prompt).find()) return null;
    JsonNode messages = body.path("messages");
    if (!messages.isArray()) return null;
    for (int i = messages.size() - 1; i >= 0; i--) {
      JsonNode msg = messages.get(i);
      if (!"assistant".equals(msg.path("role").asText(""))) continue;
      Matcher m = GENERATED_IMAGE_MARKDOWN.matcher(msg.path("content").asText(""));
      if (m.find()) return m.group(1);
    }
    return null;
  }

  private String extractPriorUserMessage(JsonNode body) {
    JsonNode messages = body.path("messages");
    if (!messages.isArray()) return null;
    for (int i = messages.size() - 2; i >= 0; i--) {
      JsonNode msg = messages.get(i);
      if ("user".equals(msg.path("role").asText(""))) {
        String content = msg.path("content").asText("");
        return content.isBlank() ? null : content;
      }
    }
    return null;
  }

  /**
   * Builds the message list for the live fast stream: the router's system message, the earlier
   * turns the client sent, then the current prompt. OpenAI clients resend the whole conversation
   * every turn; before 2026-11-07 the fast stream sent Ollama only the current prompt, so a
   * follow-up like "summarize that course" had nothing to refer back to. The client's own system
   * message is dropped (the router's applies) and image parts reduce to their text. {@link
   * ProtocolUtils#ollamaStream(ArrayNode, ProtocolUtils.ChunkHandler)} keeps the most recent turns.
   *
   * @param history the earlier turns, from {@link #priorTurns}
   * @param prompt the current prompt (the final user message, already extracted)
   * @return the messages to stream
   */
  private ArrayNode conversation(List<ChatTurn> history, String prompt) {
    ArrayNode out = mapper.createArrayNode();
    out.addObject().put("role", "system").put("content", localConfig.getSystemMessage());
    for (ChatTurn turn : history) {
      out.addObject().put("role", turn.role()).put("content", turn.text());
    }
    out.addObject().put("role", "user").put("content", prompt);
    return out;
  }

  /**
   * Returns the user and assistant turns before the request's final user message, oldest first.
   * System and tool messages and blank turns are skipped; image parts reduce to their text.
   */
  private static List<ChatTurn> priorTurns(JsonNode body) {
    List<ChatTurn> turns = new ArrayList<>();
    JsonNode messages = body.path("messages");
    int current = -1;
    if (messages.isArray()) {
      for (int i = messages.size() - 1; i >= 0; i--) {
        if ("user".equals(messages.get(i).path("role").asText(""))) {
          current = i;
          break;
        }
      }
    }
    for (int i = 0; i < current; i++) {
      JsonNode msg = messages.get(i);
      String role = msg.path("role").asText("");
      String text = text(msg.path("content"));
      if (("user".equals(role) || "assistant".equals(role)) && !text.isBlank()) {
        turns.add(new ChatTurn(role, text));
      }
    }
    return turns;
  }

  /** Returns the text of the conversation's first user message, or {@code null} if none. */
  private static String firstUserMessage(JsonNode body) {
    for (JsonNode msg : body.path("messages")) {
      if ("user".equals(msg.path("role").asText(""))) return text(msg.path("content"));
    }
    return null;
  }

  /** Returns a message's text: a plain string, or the text parts of a multimodal content array. */
  private static String text(JsonNode content) {
    if (!content.isArray()) return content.asText("");
    StringBuilder sb = new StringBuilder();
    for (JsonNode part : content) {
      if ("text".equals(part.path("type").asText(""))) {
        if (!sb.isEmpty()) sb.append('\n');
        sb.append(part.path("text").asText(""));
      }
    }
    return sb.toString();
  }

  /**
   * Handles {@code GET /v1/models}.
   *
   * @return the cluster model catalogue wrapped in an OpenAI-format {@code "list"} response
   */
  public ResponseEntity<ObjectNode> handleListModels() {
    return ResponseEntity.ok(adapter.buildModelsList());
  }

  // ── Streaming — from Ollama ───────────────────────────────────────────────

  private void streamOllamaToOpenAiSse(ArrayNode messages, String modelHint, SseEmitter emitter)
      throws Exception {
    String chatId = chatId();
    String display = display(modelHint);
    long created = Instant.now().getEpochSecond();

    emitChunk(emitter, chatId, display, created, "assistant", "", null);

    protocolUtils.ollamaStream(
        messages,
        (text, done) -> {
          if (!done && !text.isEmpty())
            emitChunk(emitter, chatId, display, created, null, text, null);
        });

    emitChunk(emitter, chatId, display, created, null, "", "stop");
    emitter.send(SseEmitter.event().data("[DONE]"));
  }

  // ── Streaming — from a specialist route ───────────────────────────────────

  /**
   * Streams a specialist route as OpenAI chunks: one per piece {@link
   * DispatchService#streamByCategory} hands over (the whole answer at once for routes that don't
   * stream).
   */
  private void streamSpecialistToOpenAiSse(
      String category, String sid, String prompt, String modelHint, SseEmitter emitter)
      throws IOException {
    String chatId = chatId();
    String display = display(modelHint);
    long created = Instant.now().getEpochSecond();

    emitChunk(emitter, chatId, display, created, "assistant", "", null);
    dispatch.streamByCategory(
        category,
        sid,
        prompt,
        text -> {
          if (text == null || text.isEmpty()) return;
          try {
            emitChunk(emitter, chatId, display, created, null, text, null);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        });
    emitChunk(emitter, chatId, display, created, null, "", "stop");
    emitter.send(SseEmitter.event().data("[DONE]"));
  }

  // ── SSE helpers ───────────────────────────────────────────────────────────

  private void emitChunk(
      SseEmitter emitter,
      String id,
      String model,
      long created,
      String role,
      String content,
      String finishReason)
      throws IOException {
    ObjectNode delta = mapper.createObjectNode();
    if (role != null) delta.put("role", role);
    if (content != null) delta.put("content", content);

    ObjectNode choice = mapper.createObjectNode().put("index", 0);
    choice.set("delta", delta);
    if (finishReason != null) choice.put("finish_reason", finishReason);
    else choice.putNull("finish_reason");

    ObjectNode chunk =
        mapper
            .createObjectNode()
            .put("id", id)
            .put("object", "chat.completion.chunk")
            .put("created", created)
            .put("model", model);
    chunk.putArray("choices").add(choice);

    emitter.send(
        SseEmitter.event().data(mapper.writeValueAsString(chunk), MediaType.APPLICATION_JSON));
  }

  private SseEmitter sseEmitter(SseTask task) {
    SseEmitter emitter = new SseEmitter(localConfig.getDefaultModelTimeoutMs());
    CompletableFuture.runAsync(
        () -> {
          try {
            task.run(emitter);
            emitter.complete();
          } catch (Exception e) {
            emitter.completeWithError(e);
          }
        });
    return emitter;
  }

  @FunctionalInterface
  private interface SseTask {
    void run(SseEmitter emitter) throws Exception;
  }

  private String display(String modelHint) {
    return (modelHint != null && !modelHint.isBlank())
        ? modelHint
        : localConfig.getDefaultModelName();
  }

  private static String chatId() {
    return "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
  }

  private static String sid(String sessionId) {
    return (sessionId != null) ? sessionId : UUID.randomUUID().toString();
  }
}
