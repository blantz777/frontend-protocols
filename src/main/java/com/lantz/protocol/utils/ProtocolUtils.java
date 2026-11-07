package com.lantz.protocol.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.mcpserver.config.McpToolProvider;
import com.lantz.mcpserver.pojo.ToolDefinition;
import com.lantz.mcpserver.pojo.ToolParameter;
import com.lantz.protocol.interfaces.LocalConfig;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.stereotype.Component;

/**
 * Shared protocol utilities: Ollama streaming infrastructure and MCP tool argument/result helpers
 * used across the Anthropic, Ollama, and OpenAI service paths.
 */
@Component
@ConditionalOnMissingClass("com.lantz.protocol.ProtocolUtils")
public class ProtocolUtils {

  private static final Logger log = LoggerFactory.getLogger(ProtocolUtils.class);

  @Value("${ollama.stream.max-turns:30}")
  private int ollamaMaxTurns;

  @Value("${ollama.stream.num-ctx:32768}")
  private int ollamaNumCtx;

  private final LocalConfig localConfig;
  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates a {@code ProtocolUtils} bound to the given deployment configuration.
   *
   * @param localConfig deployment-specific configuration used for model URL, name, and timeout
   */
  public ProtocolUtils(LocalConfig localConfig) {
    this.localConfig = localConfig;
  }

  // ── Tool-result narration ─────────────────────────────────────────────────

  /**
   * Builds the prompt that has the fast model turn an MCP tool result into an answer. Shared by
   * every narration path (Ollama and Anthropic here, and the router's keyword-dispatch path) so
   * they all word answers the same way.
   *
   * <p>The earlier wording ("provide a concise, conversational response based on this data") made
   * qwen3.5:4b open every answer with "Based on the search results…", and on most paths never
   * showed it the question, so it summarized the results instead of answering. Tested 2026-11-07 on
   * real SearXNG results: this wording removed the opener in every run and still said so plainly
   * when the results lacked the answer.
   *
   * @param question the user's question, or {@code null}/blank when there is none (e.g. a tool run
   *     after a "yes" confirmation)
   * @param toolText the tool's text result
   * @return the narration prompt
   */
  public static String narrationPrompt(String question, String toolText) {
    boolean hasQuestion = question != null && !question.isBlank();
    return (hasQuestion
            ? "Question: " + question + "\n\nInformation to answer it from:"
            : "Information:")
        + "\n\n"
        + toolText
        + "\n\n"
        + (hasQuestion
            ? "Answer the question concisely and conversationally using only this information."
            : "Present this information concisely and conversationally.")
        + " Lead with the answer itself, stated plainly as fact. Do not open with a phrase like"
        + " \"Based on the search results\" or \"According to the information\", and do not"
        + " mention that a search or tool was run. If the information does not answer the"
        + " question, say so explicitly rather than guessing.";
  }

  // ── Ollama streaming ──────────────────────────────────────────────────────

  /** Token-stream callback passed to {@link #ollamaStream}. */
  @FunctionalInterface
  public interface ChunkHandler {
    /**
     * Receives one token chunk from the stream.
     *
     * @param text the token text (may be empty on the final done=true call)
     * @param done {@code true} on the final chunk
     * @throws IOException if writing to the response stream fails
     */
    void handle(String text, boolean done) throws IOException;
  }

  /**
   * Opens a streaming {@code /api/chat} call to Ollama, invokes {@code handler} for each token, and
   * returns the total token count.
   *
   * @param prompt the user prompt to send
   * @param handler callback invoked for each token and the final done marker
   * @return the number of non-empty token chunks received
   * @throws Exception if the HTTP call fails or the stream cannot be read
   */
  public int ollamaStream(String prompt, ChunkHandler handler) throws Exception {
    ObjectNode sysMsg =
        mapper
            .createObjectNode()
            .put("role", "system")
            .put("content", localConfig.getSystemMessage());
    ObjectNode userMsg = mapper.createObjectNode().put("role", "user").put("content", prompt);
    ArrayNode messages = mapper.createArrayNode().add(sysMsg).add(userMsg);
    return ollamaStream(messages, handler);
  }

  /**
   * Streams a {@code /api/chat} call to Ollama for a pre-built message array using the default
   * model.
   *
   * @param messages the conversation messages (system message first, if any)
   * @param handler callback invoked for each token and the final done marker
   * @return the number of non-empty token chunks received
   * @throws Exception if the HTTP call fails or the stream cannot be read
   */
  public int ollamaStream(ArrayNode messages, ChunkHandler handler) throws Exception {
    return ollamaStream(messages, null, handler);
  }

  /**
   * Streams a {@code /api/chat} call to Ollama for a pre-built message array, optionally overriding
   * the model.
   *
   * @param messages the conversation messages (system message first, if any)
   * @param modelOverride model name to use instead of the configured default; ignored if {@code
   *     null} or blank
   * @param handler callback invoked for each token and the final done marker
   * @return the number of non-empty token chunks received
   * @throws Exception if the HTTP call fails or the stream cannot be read
   */
  public int ollamaStream(ArrayNode messages, String modelOverride, ChunkHandler handler)
      throws Exception {
    String url = localConfig.getDefaultModelUrl();
    String model =
        (modelOverride != null && !modelOverride.isBlank())
            ? modelOverride
            : localConfig.getDefaultModelName();
    long timeout = parseTimeoutSecs(localConfig.getDefaultModelTimeout(), 180);

    // Separate system message from conversation turns.
    boolean hasSystem =
        !messages.isEmpty() && "system".equals(messages.get(0).path("role").asText(""));
    ArrayNode turns = mapper.createArrayNode();
    int msgStart = hasSystem ? 1 : 0;
    for (int i = msgStart; i < messages.size(); i++) turns.add(messages.get(i));

    // Keep only the most recent turns to avoid overwhelming small models with long history.
    // Always keep an even number (user+assistant pairs) so the last message is from the user.
    int maxTurns = ollamaMaxTurns;
    if (turns.size() > maxTurns) {
      int drop = turns.size() - maxTurns;
      // drop must be even to preserve user/assistant pairing
      if (drop % 2 != 0) drop++;
      ArrayNode trimmed = mapper.createArrayNode();
      for (int i = drop; i < turns.size(); i++) trimmed.add(turns.get(i));
      turns = trimmed;
    }

    // Prepend system message.
    ArrayNode finalMessages = mapper.createArrayNode();
    finalMessages.add(
        mapper
            .createObjectNode()
            .put("role", "system")
            .put("content", localConfig.getSystemMessage()));
    finalMessages.addAll(turns);

    log.info(
        "OllamaStream → {} model={} messages={} (history turns={})",
        url,
        model,
        finalMessages.size(),
        turns.size());

    ObjectNode body = mapper.createObjectNode();
    body.put("model", model);
    body.set("messages", finalMessages);
    body.put("stream", true);
    // Fast path: never let a thinking-capable model (e.g. qwen3.5) spend the token budget on
    // reasoning before the first visible token. Ignored by models without thinking support.
    body.put("think", false);
    body.putObject("options").put("num_ctx", ollamaNumCtx).put("num_predict", 2048);

    long start = System.currentTimeMillis();

    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url + "/api/chat"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(timeout))
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
            .build();

    HttpResponse<InputStream> response =
        client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    if (response.statusCode() != 200)
      throw new IllegalStateException("Ollama returned HTTP " + response.statusCode());

    int tokenCount = 0;
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        if (line.isBlank()) continue;
        try {
          JsonNode chunk = mapper.readTree(line);
          boolean done = chunk.path("done").asBoolean(false);
          String text = chunk.path("message").path("content").asText("");
          if (!done && !text.isEmpty()) tokenCount++;
          handler.handle(text, done);
        } catch (Exception e) {
          log.warn("OllamaStream: failed to parse chunk: {}", e.getMessage());
        }
      }
    }
    log.info("OllamaStream ← {} tokens in {}ms", tokenCount, System.currentTimeMillis() - start);
    return tokenCount;
  }

  // ── MCP tool argument construction ────────────────────────────────────────

  /**
   * Builds the tool input JSON for the given tool name by extracting the relevant content from the
   * natural-language prompt.
   *
   * @param om the Jackson mapper used to build the result node
   * @param provider the MCP tool provider used to look up parameter names for unknown tools
   * @param toolName the MCP tool name (e.g. {@code "generate_image"})
   * @param prompt the user prompt from which argument values are extracted
   * @return a JSON object containing the tool arguments keyed by parameter name
   */
  public ObjectNode buildToolArguments(
      ObjectMapper om, McpToolProvider provider, String toolName, String prompt) {
    ObjectNode args = om.createObjectNode();
    switch (toolName) {
      case "generate_image" -> buildImageToolArguments(args, prompt);
      case "deep_code_review" -> args.put("code", extractCodeBlock(prompt));
      case "review_file" -> args.put("path", extractPath(prompt));
      case "review_directory" -> args.put("path", extractPath(prompt));
      case "generate_with_plan" -> args.put("description", prompt);
      default -> {
        java.util.Optional<ToolDefinition> definition =
            provider.toolDefinitions().stream()
                .filter(t -> t.name().equalsIgnoreCase(toolName))
                .findFirst();
        java.util.List<ToolParameter> params =
            definition.map(ToolDefinition::parameters).orElse(java.util.List.of());
        if (params.isEmpty()) {
          args.put("input", extractParamValue("input", prompt));
        } else {
          String firstParam = params.get(0).name();
          args.put(firstParam, extractParamValue(firstParam, prompt));
          // Only the first parameter is ever filled from free text — a tool with other
          // *required* parameters (e.g. a GitHub tool needing owner/repo alongside body) can't
          // be safely invoked from a single unstructured prompt. Surface what's missing instead
          // of dispatching a call the remote tool will reject anyway.
          java.util.List<String> stillMissing =
              params.stream().skip(1).filter(p -> !p.optional()).map(ToolParameter::name).toList();
          if (!stillMissing.isEmpty()) {
            throw new MissingToolArgumentsException(toolName, stillMissing);
          }
        }
      }
    }
    return args;
  }

  /**
   * Marker prefix an OpenAI-compatible service (which has no real LLM deciding tool arguments) can
   * prepend to a prompt to force-route a detected "edit the previous image" follow-up straight to
   * {@code generate_image} with the derived source URL, bypassing this class's generic
   * first-parameter extraction. Mirrors the identical constant in Ai-router's {@code
   * GenerateImageTool} — kept in sync manually since the two live in different published artifacts.
   */
  private static final Pattern EDIT_IMAGE_MARKER =
      Pattern.compile("^\\[\\[EDIT_IMAGE_URL:(\\S+)]]\\s*(.*)$", Pattern.DOTALL);

  private static final Pattern RAW_IMAGE_URL = Pattern.compile("https?://\\S+");

  /**
   * Builds {@code generate_image} arguments, recognizing two ways an existing image can be threaded
   * through the single-string prompt pipeline:
   *
   * <ul>
   *   <li>An {@link #EDIT_IMAGE_MARKER}-prefixed prompt (added by {@code OpenAiService} when it
   *       detects a "that image, but instead..." follow-up) — the URL becomes {@code
   *       edit_image_url} and the remaining text becomes the edit instruction.
   *   <li>A bare {@code http(s)://} URL appearing anywhere in the prompt (the user pasting a link
   *       themselves) — it becomes {@code reference_image_url} and is stripped from the descriptive
   *       prompt text.
   * </ul>
   *
   * Neither case matching falls back to the previous behavior: the whole prompt as-is.
   */
  private void buildImageToolArguments(final ObjectNode args, final String prompt) {
    final Matcher editMatcher = EDIT_IMAGE_MARKER.matcher(prompt);
    if (editMatcher.matches()) {
      args.put("edit_image_url", editMatcher.group(1));
      args.put("prompt", editMatcher.group(2).strip());
      return;
    }
    final Matcher urlMatcher = RAW_IMAGE_URL.matcher(prompt);
    if (urlMatcher.find()) {
      final String rawUrl = urlMatcher.group();
      // Trailing punctuation (sentence-ending period, closing quote/paren) is very likely part of
      // the surrounding sentence, not the URL itself.
      final String url = rawUrl.replaceAll("[.,!?)\\]}\"']+$", "");
      final String remaining =
          (prompt.substring(0, urlMatcher.start())
                  + prompt.substring(urlMatcher.start() + url.length()))
              .replaceAll("\\s{2,}", " ")
              .strip();
      args.put("reference_image_url", url);
      args.put("prompt", remaining.isEmpty() ? prompt : remaining);
      return;
    }
    args.put("prompt", prompt);
  }

  /**
   * Extracts plain text from an MCP tool result content array.
   *
   * @param result the {@code content} array from the MCP tool result
   * @return concatenated text content from all {@code type:"text"} items
   */
  public String extractTextFromToolResult(ArrayNode result) {
    StringBuilder sb = new StringBuilder();
    for (JsonNode item : result)
      if ("text".equals(item.path("type").asText())) sb.append(item.path("text").asText(""));
    return sb.toString();
  }

  // ── Private helpers ───────────────────────────────────────────────────────

  private String extractParamValue(String paramName, String prompt) {
    if ("location".equalsIgnoreCase(paramName)) return extractLocation(prompt);
    return prompt;
  }

  private String extractLocation(String prompt) {
    String clean = prompt.replaceAll("[?!.,]+$", "").strip();
    clean = clean.replaceAll("(?i)^Use [\\w_]+:\\s*", "");
    int nl = clean.lastIndexOf('\n');
    if (nl >= 0) {
      // Use the last line — the current user question — not the first.
      // When context from a prior turn is prepended (e.g. "weather in miami?\nwhat about dallas?"),
      // the city being asked about now is on the last line.
      String last = clean.substring(nl + 1).replaceAll("[?!.,]+$", "").strip();
      if (!last.isEmpty()) clean = last;
    }
    Matcher m =
        Pattern.compile(
                "(?i)\\b(?:in|for)\\s+([A-Z][\\w \\t,'-]+?)(?:\\s+(?:today|tonight|this\\s+\\w+|tomorrow|next\\s+\\w+))?$")
            .matcher(clean);
    if (m.find()) return m.group(1).replaceAll(",+$", "").strip();
    String stripped =
        clean
            .replaceAll("(?i)^(?:and\\s+)?what about\\s+(?:in\\s+|for\\s+)?", "")
            .replaceAll("(?i)^(what(?:'s| is) the |how is the |is it going to |will it )", "")
            .replaceAll(
                "(?i)^(weather|forecast|temperature|rain|snow|climate)\\s+(today\\s+|tonight\\s+)?",
                "")
            .replaceAll("(?i)^(in|for)\\s+", "")
            .strip();
    return stripped.isEmpty() ? prompt : stripped;
  }

  private String extractCodeBlock(String prompt) {
    Matcher m = Pattern.compile("```(?:\\w+)?\\n?(.*?)```", Pattern.DOTALL).matcher(prompt);
    return m.find() ? m.group(1).strip() : prompt;
  }

  private String extractPath(String prompt) {
    // Strip XML-tagged injections (e.g. <local-command-caveat>…</local-command-caveat>)
    // that Claude Code injects around shell-command output before any path matching.
    String clean = prompt.replaceAll("(?s)<[\\w-]+>.*?</[\\w-]+>", " ").strip();

    // Explicit keyword pattern: "review directory: <path>" / "review_directory <path>"
    Matcher keyword =
        Pattern.compile("(?i)review[_ ](?:directory|file)[:\\s]+([^\\s]+)").matcher(clean);
    if (keyword.find()) return keyword.group(1);

    // Relative path starting with ./ or ../ — must be matched before the absolute
    // pattern so the leading dot is not consumed by the /… branch.
    Matcher rel = Pattern.compile("(\\.{1,2}/[\\w.~-]+(?:/[\\w.~-]+)*)").matcher(clean);
    if (rel.find()) return rel.group(1);

    // Absolute or home-relative path with at least two segments (/a/b or ~/a/b).
    // Single-word pseudo-paths like /local-command-caveat are excluded by requiring
    // at least one additional segment after the first component.
    Matcher abs =
        Pattern.compile("(~/[\\w.~-]+(?:/[\\w.~-]+)*|/[\\w.~-]+(?:/[\\w.~-]+)+)").matcher(clean);
    if (abs.find()) return abs.group(1);

    // Nothing recognisable found — return empty string so the tool reports a clean
    // "path is required" error rather than passing a multi-KB blob as the path.
    return "";
  }

  private static long parseTimeoutSecs(String value, long fallback) {
    if (value != null && value.endsWith("s")) {
      try {
        return Long.parseLong(value.substring(0, value.length() - 1));
      } catch (NumberFormatException ignored) {
      }
    }
    return fallback;
  }
}
