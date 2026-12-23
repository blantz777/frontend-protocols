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
package net.blantz.protocol.anthropic;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.testutil.RecordingBackend;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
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
      backend.done = new net.blantz.protocol.backend.ChatEvent.Done(6, 50);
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

  @Nested
  @DisplayName("decode edge cases")
  class DecodeEdges {

    private final String toolTail =
        ",{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\",\"name\":\"x\"}]},"
            + "{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"content\":\"r\"}]}]}";

    @Test
    @DisplayName("Claude Code's own session id wins over the API-key session")
    void claudeCodeSession() throws Exception {
      req.addHeader("X-Claude-Code-Session-Id", "abc-session");
      final JsonNode body = json("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
      assertAll(
          () ->
              assertEquals(
                  new SessionIdExtractor().claudeCodeSession(req, body),
                  service.decode(body, req).sessionId()),
          () -> assertNull(service.decode(body, req).toolResult(), "not a tool result"));
    }

    @Test
    @DisplayName("slash commands: only without a tool result; <command-args> before an inline line")
    void slashCommands() throws Exception {
      assertAll(
          () ->
              assertNull(
                  decode(
                          """
                          {"messages":[{"role":"user","content":[
                            {"type":"tool_result","tool_use_id":"t","content":"r"},
                            {"type":"text","text":"<command-name>/mcp__srv__web_search</command-name>"}]}]}""")
                      .slashTool()),
          () ->
              assertEquals(
                  "x hello",
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":"
                              + "\"<command-args>x</command-args> hello\"}]}")
                      .prompt(),
                  "no slash command: the stripped prompt"),
          () ->
              assertEquals(
                  "A",
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":"
                              + "\"<command-name>/mcp__srv__t</command-name><command-args>A</command-args>"
                              + "\\n/mcp__srv__t B\"}]}")
                      .prompt()));
    }

    @Test
    @DisplayName("the called tool: the first message can be it, and a bare __ prefix is dropped")
    void calledTool() throws Exception {
      assertEquals(
          "x",
          decode(
                  """
                  {"messages":[
                    {"role":"assistant","content":[{"type":"tool_use","name":"__x"}]},
                    {"role":"user","content":[{"type":"tool_result","content":"r"}]}]}""")
              .toolResult()
              .toolName());
    }

    @Test
    @DisplayName("the called tool comes from the assistant, not a tool_use block in a user turn")
    void calledToolIgnoresUserTurns() throws Exception {
      assertEquals(
          "a",
          decode(
                  """
                  {"messages":[
                    {"role":"assistant","content":[{"type":"tool_use","name":"a"}]},
                    {"role":"user","content":[{"type":"tool_use","name":"b"},
                      {"type":"tool_result","content":"r"}]}]}""")
              .toolResult()
              .toolName());
    }

    @Test
    @DisplayName("the question skips blank user turns and non-text blocks; command args alone")
    void questions() throws Exception {
      assertAll(
          () ->
              assertEquals(
                  "Q",
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":\"Q\"},"
                              + "{\"role\":\"user\",\"content\":\"<system-reminder>x</system-reminder>\"}"
                              + toolTail)
                      .toolResult()
                      .question()),
          () ->
              assertEquals(
                  "Q",
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":["
                              + "{\"type\":\"image\",\"text\":\"alt\"},{\"type\":\"text\",\"text\":\"Q\"}]}"
                              + toolTail)
                      .toolResult()
                      .question()),
          () ->
              assertEquals(
                  "Tampa",
                  decode(
                          "{\"messages\":[{\"role\":\"user\",\"content\":"
                              + "\"<command-args>Tampa</command-args> extra\"}"
                              + toolTail)
                      .toolResult()
                      .question()));
    }
  }

  @Nested
  @DisplayName("duplicate edge cases")
  class DuplicateEdges {

    @Test
    @DisplayName("a tool_result block without content is not a tool result, so never a duplicate")
    void contentlessResult() throws Exception {
      final String body =
          "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t9\"}]}]}";
      service.handleMessages(json(body), req);
      service.handleMessages(json(body), req);
      assertEquals(2, backend.requests.size());
    }

    @Test
    @DisplayName("the tool_result's id is found after a text block")
    void idAfterText() throws Exception {
      final String body =
          "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"note\"},"
              + "{\"type\":\"tool_result\",\"tool_use_id\":\"t1\",\"content\":\"r\"}]}]}";
      service.handleMessages(json(body), req);
      service.handleMessages(json(body), req);
      assertEquals(1, backend.requests.size());
    }
  }

  @Test
  @DisplayName("count_tokens counts only block lists' text strings")
  void countTokensShapes() throws Exception {
    assertEquals(
        2,
        service
            .countTokens(
                json(
                    """
                    {"system":"abcdabcd",
                     "messages":[{"content":{"text":"abcdabcd"}},
                                 {"content":[{"type":"text","text":12345678}]}]}"""))
            .getBody()
            .path("input_tokens")
            .asInt());
  }

  @Test
  @DisplayName("a request off the Claude Code path without any session gets a fresh one")
  void freshSession() throws Exception {
    assertTrue(
        service
                .decode(
                    json("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
                    new MockHttpServletRequest("POST", "/other"))
                .sessionId()
            != null);
  }
}
