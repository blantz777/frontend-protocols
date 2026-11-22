package com.lantz.protocol.anthropic;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.protocol.backend.ChatRequest;
import com.lantz.protocol.backend.ModelInfo;
import com.lantz.protocol.testutil.RecordingBackend;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.SessionIdExtractor;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/** Decoding Claude Code requests, the duplicate windows, and the side endpoints. */
@DisplayName("AnthropicService")
class AnthropicServiceTest {

  private final RecordingBackend backend = new RecordingBackend("ok");
  private final AnthropicService service =
      new AnthropicService(
          backend, new FormatAdapter("srv"), new SessionIdExtractor(), new AnthropicUtils(), 1_000);
  private final ObjectMapper mapper = new ObjectMapper();
  private final MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/messages");

  private JsonNode json(final String s) throws Exception {
    return mapper.readTree(s);
  }

  private ChatRequest decode(final String body) throws Exception {
    return service.decode(json(body), req);
  }

  @Nested
  @DisplayName("decode")
  class Decode {

    @Test
    @DisplayName("without a Claude Code session the API key + hour session is used")
    void apiKeySession() throws Exception {
      req.addHeader("x-api-key", "sk-1");
      final ChatRequest r = decode("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
      assertAll(
          () -> assertTrue(r.sessionId().startsWith("claude:")),
          () -> assertFalse(r.stream()),
          () -> assertFalse(r.has(ChatRequest.Flag.CLIENT_TOOLS)),
          () -> assertEquals(List.of(), r.history()));
    }

    @Test
    @DisplayName(
        "Claude Code's background job (unstreamed, own system prompt, no tools) is a side request")
    void backgroundJob() throws Exception {
      final String user =
          "\"messages\":[{\"role\":\"user\",\"content\":\"Current state: working (for 1m)\"}]";
      final String tools =
          ",\"tools\":[{\"name\":\"Bash\",\"input_schema\":{\"type\":\"object\"}}]";
      assertAll(
          () ->
              assertTrue(
                  decode("{\"system\":[{\"type\":\"text\",\"text\":\"Classify\"}]," + user + "}")
                      .has(ChatRequest.Flag.AUXILIARY)),
          () ->
              assertTrue(
                  decode("{\"system\":\"Classify\"," + user + "}").has(ChatRequest.Flag.AUXILIARY)),
          () ->
              assertFalse(
                  decode("{\"stream\":true,\"system\":\"Classify\"," + user + "}")
                      .has(ChatRequest.Flag.AUXILIARY),
                  "a streamed turn"),
          () -> assertFalse(decode("{" + user + "}").has(ChatRequest.Flag.AUXILIARY), "no system"),
          () ->
              assertFalse(
                  decode("{\"system\":\" \"," + user + "}").has(ChatRequest.Flag.AUXILIARY),
                  "blank system"),
          () ->
              assertFalse(
                  decode("{\"system\":[]," + user + "}").has(ChatRequest.Flag.AUXILIARY),
                  "empty system"),
          () ->
              assertFalse(
                  decode("{\"system\":\"Classify\"," + user + tools + "}")
                      .has(ChatRequest.Flag.AUXILIARY),
                  "offers tools"),
          () ->
              assertFalse(
                  decode(
                          """
                          {"system":"x","messages":[
                            {"role":"user","content":"q"},
                            {"role":"assistant","content":[{"type":"tool_use","name":"web_search"}]},
                            {"role":"user","content":[{"type":"tool_result","content":"r"}]}]}""")
                      .has(ChatRequest.Flag.AUXILIARY),
                  "a tool result"));
    }

    @Test
    @DisplayName("an inline slash command's text is the prompt")
    void inlineSlash() throws Exception {
      final ChatRequest r =
          decode(
              """
              {"messages":[{"role":"user","content":
                "<local-command-stdout>Unknown command: /mcp__srv__get_weather_forecast</local-command-stdout>\\n/mcp__srv__get_weather_forecast tomorrow in Tampa"}]}""");
      assertAll(
          () -> assertEquals("get_weather_forecast", r.slashTool()),
          () -> assertEquals("tomorrow in Tampa", r.prompt()));
    }

    @Test
    @DisplayName("a slash command without arguments keeps the stripped prompt")
    void slashWithoutArgs() throws Exception {
      final ChatRequest r =
          decode(
              """
              {"messages":[{"role":"user","content":"<command-name>/mcp__srv__web_search</command-name>"}]}""");
      assertAll(
          () -> assertEquals("web_search", r.slashTool()), () -> assertEquals("", r.prompt()));
    }

    @Test
    @DisplayName("a tool result carries the tool, its text and the question that led to it")
    void toolResult() throws Exception {
      final ChatRequest r =
          decode(
              """
              {"messages":[
                {"role":"user","content":[{"type":"text","text":"<system-reminder>x</system-reminder>"},
                                          {"type":"text","text":"<command-args>Tampa</command-args>"}]},
                {"role":"assistant","content":"thinking"},
                {"role":"assistant","content":[{"type":"text","text":"ok"},{"type":"tool_use","name":"web_search"}]},
                {"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":[{"type":"text","text":"result"}]}]}]}""");
      assertEquals(new ChatRequest.ToolResult("web_search", "result", "Tampa"), r.toolResult());
    }

    @Test
    @DisplayName("the question falls back through plain text, stripped text and none")
    void questionVariants() throws Exception {
      final String tail =
          ",{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\",\"name\":\"x\"}]},"
              + "{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"content\":\"r\"}]}]}";
      assertAll(
          () ->
              assertEquals(
                  "plain",
                  decode("{\"messages\":[{\"role\":\"user\",\"content\":\"plain\"}" + tail)
                      .toolResult()
                      .question()),
          () ->
              assertEquals(
                  "Miami",
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":\"<command-args>Miami</command-args>\"}"
                              + tail)
                      .toolResult()
                      .question()),
          () ->
              assertNull(
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":\"<system-reminder>r</system-reminder>\"},"
                              + "{\"role\":\"user\",\"content\":[{\"type\":\"image\"},{\"type\":\"text\",\"text\":\" \"}]}"
                              + tail)
                      .toolResult()
                      .question()),
          () ->
              assertNull(
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"content\":\"r\"}]}]}")
                      .toolResult()
                      .toolName()));
    }
  }

  @Nested
  @DisplayName("duplicates")
  class Duplicates {

    private final AtomicLong now = new AtomicLong(100_000);

    private String toolResultBody(final String id) {
      return "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\","
          + "\"tool_use_id\":\""
          + id
          + "\",\"content\":\"r\"}]}]}";
    }

    @Test
    @DisplayName("a repeated tool_result id is answered again after the window")
    void toolResultWindow() throws Exception {
      service.useClock(now::get);
      service.handleMessages(json(toolResultBody("t1")), req);
      assertEquals(1, backend.requests.size());
      service.handleMessages(json(toolResultBody("t1")), req);
      assertEquals(1, backend.requests.size(), "duplicate inside the window");
      now.addAndGet(AnthropicService.DEDUP_WINDOW_MS);
      service.handleMessages(json(toolResultBody("t1")), req);
      assertEquals(2, backend.requests.size());
    }

    @Test
    @DisplayName("a tool_result without an id is never a duplicate")
    void toolResultWithoutId() throws Exception {
      service.handleMessages(json(toolResultBody(" ")), req);
      service.handleMessages(json(toolResultBody(" ")), req);
      assertEquals(2, backend.requests.size());
    }

    @Test
    @DisplayName("a non-streaming answer is a message")
    void nonStream() throws Exception {
      final Object result =
          service.handleMessages(
              json("{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"), req);
      assertTrue(result instanceof ResponseEntity<?>);
      backend.done = new com.lantz.protocol.backend.ChatEvent.Done(6, 50);
      final Object counted =
          service.handleMessages(
              json("{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hi2\"}]}"),
              req);
      final com.fasterxml.jackson.databind.JsonNode usage =
          ((com.fasterxml.jackson.databind.JsonNode) ((ResponseEntity<?>) counted).getBody())
              .path("usage");
      assertEquals(50, usage.path("input_tokens").asInt());
      assertEquals(6, usage.path("output_tokens").asInt());
    }
  }

  @Test
  @DisplayName("an empty model list has null first/last ids")
  void emptyModels() {
    assertAll(
        () -> assertTrue(service.handleListModels().getBody().path("first_id").isNull()),
        () ->
            assertEquals(
                "claude-a",
                new AnthropicService(
                        new RecordingBackend("x").models(List.of(new ModelInfo("a", "A"))),
                        new FormatAdapter("srv"),
                        new SessionIdExtractor(),
                        new AnthropicUtils(),
                        1_000)
                    .handleListModels()
                    .getBody()
                    .path("last_id")
                    .asText()));
  }

  @Test
  @DisplayName("count_tokens counts string and block text in system and messages")
  void countTokens() throws Exception {
    assertEquals(
        3,
        service
            .countTokens(
                json(
                    """
                    {"system":[{"type":"text","text":"abcd"},"efgh",{"type":"image"}],
                     "messages":[{"content":"ijkl"},{"content":7}]}"""))
            .getBody()
            .path("input_tokens")
            .asInt());
  }

  @Test
  @DisplayName("the claude- picker prefix is removed unless it names a real Claude model")
  void stripPrefix() {
    assertAll(
        () -> assertEquals("planner", AnthropicService.stripClaudePrefix("claude-planner")),
        () -> assertEquals("claude-opus-4", AnthropicService.stripClaudePrefix("claude-opus-4")),
        () -> assertEquals("claude-haiku-4", AnthropicService.stripClaudePrefix("claude-haiku-4")),
        () -> assertEquals("auto", AnthropicService.stripClaudePrefix("auto")),
        () -> assertNull(AnthropicService.stripClaudePrefix(null)));
  }
}
