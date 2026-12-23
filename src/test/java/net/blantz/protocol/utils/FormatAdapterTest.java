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
package net.blantz.protocol.utils;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import net.blantz.protocol.backend.ModelInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("FormatAdapter")
class FormatAdapterTest {

  private FormatAdapter adapter;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    adapter = new FormatAdapter("private-cluster");
  }

  // ── extractPrompt ─────────────────────────────────────────────────────────

  @Nested
  @DisplayName("extractPrompt")
  class ExtractPrompt {

    @Test
    @DisplayName("extracts last user text from OpenAI format")
    void openAiTextMessage() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      addTextMessage(messages, "user", "hello from user");
      assertEquals("hello from user", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    @Test
    @DisplayName("extracts last user text from Ollama format")
    void ollamaTextMessage() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      addTextMessage(messages, "user", "ollama prompt");
      assertEquals("ollama prompt", adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA));
    }

    @Test
    @DisplayName("extracts last user text from Anthropic format")
    void anthropicTextMessage() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      addTextMessage(messages, "user", "anthropic prompt");
      assertEquals("anthropic prompt", adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC));
    }

    @Test
    @DisplayName("skips assistant messages and returns last user message")
    void skipsAssistantMessages() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      addTextMessage(messages, "user", "first user");
      addTextMessage(messages, "assistant", "response");
      addTextMessage(messages, "user", "second user");
      assertEquals("second user", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    @Test
    @DisplayName("returns empty string when messages array is empty")
    void emptyMessages() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.putArray("messages");
      assertEquals("", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    @Test
    @DisplayName("extracts text from content-array Anthropic format")
    void anthropicContentArray() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      ObjectNode msg = messages.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "text").put("text", "block one ");
      content.addObject().put("type", "text").put("text", "block two");
      assertEquals(
          "block one block two", adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC));
    }

    @Test
    @DisplayName("skips non-text blocks in content array")
    void skipsNonTextBlocks() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      ObjectNode msg = messages.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "image").put("source", "data");
      content.addObject().put("type", "text").put("text", "text only");
      assertEquals("text only", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    @Test
    @DisplayName("returns empty string when no user message exists")
    void noUserMessage() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      addTextMessage(messages, "assistant", "assistant only");
      assertEquals("", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    @Test
    @DisplayName("returns empty string when messages field is not an array")
    void messagesNotArray() throws Exception {
      // messages present but as an object, not an array → !messages.isArray() true branch.
      ObjectNode body = mapper.createObjectNode();
      body.putObject("messages").put("role", "user");
      assertEquals("", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    @Test
    @DisplayName("returns empty string when user content is neither textual nor array")
    void userContentNeitherTextualNorArray() throws Exception {
      // A user message whose content is an OBJECT — content.isTextual() and content.isArray()
      // are both false, so no branch fires and the loop yields the empty fallback.
      ObjectNode body = mapper.createObjectNode();
      ArrayNode messages = body.putArray("messages");
      ObjectNode msg = messages.addObject();
      msg.put("role", "user");
      msg.putObject("content").put("nested", "value");
      assertEquals("", adapter.extractPrompt(body, FormatAdapter.Format.OPENAI));
    }

    private void addTextMessage(ArrayNode messages, String role, String text) {
      messages.addObject().put("role", role).put("content", text);
    }
  }

  // ── extractConversationId ─────────────────────────────────────────────────

  @Nested
  @DisplayName("extractConversationId")
  class ExtractConversationId {

    @Test
    @DisplayName("returns id field value when present")
    void idPresent() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("id", "conv-123");
      assertEquals("conv-123", adapter.extractConversationId(body));
    }

    @Test
    @DisplayName("returns null when id field is missing")
    void idMissing() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      assertNull(adapter.extractConversationId(body));
    }
  }

  // ── extractModel ──────────────────────────────────────────────────────────

  @Nested
  @DisplayName("extractModel")
  class ExtractModel {

    @Test
    @DisplayName("returns model field value when present")
    void modelPresent() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "gpt-4");
      assertEquals("gpt-4", adapter.extractModel(body));
    }

    @Test
    @DisplayName("returns null when model field is missing")
    void modelMissing() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      assertNull(adapter.extractModel(body));
    }
  }

  @Test
  @DisplayName("the token-count wrappers fill usage, 0 for a count not known")
  void usageWrappers() {
    final ObjectNode openAi = adapter.wrapOpenAi("x", "m", java.util.List.of(), 5, 20);
    final ObjectNode openAiNone = adapter.wrapOpenAi("x", "m", java.util.List.of(), null, null);
    final ObjectNode anthropic = adapter.wrapAnthropic("x", "m", java.util.List.of(), 5, 20);
    final ObjectNode anthropicNone =
        adapter.wrapAnthropic("x", "m", java.util.List.of(), null, null);
    assertAll(
        () -> assertEquals(20, openAi.path("usage").path("prompt_tokens").asInt()),
        () -> assertEquals(5, openAi.path("usage").path("completion_tokens").asInt()),
        () -> assertEquals(25, openAi.path("usage").path("total_tokens").asInt()),
        () -> assertEquals(0, openAiNone.path("usage").path("total_tokens").asInt()),
        () -> assertEquals(20, anthropic.path("usage").path("input_tokens").asInt()),
        () -> assertEquals(5, anthropic.path("usage").path("output_tokens").asInt()),
        () -> assertEquals(0, anthropicNone.path("usage").path("input_tokens").asInt()),
        () -> assertEquals(0, anthropicNone.path("usage").path("output_tokens").asInt()));
  }

  // ── wrapOpenAi ────────────────────────────────────────────────────────────

  @Nested
  @DisplayName("wrapOpenAi")
  class WrapOpenAi {

    @Test
    @DisplayName("wraps response text in OpenAI format with given model")
    void withModel() {
      ObjectNode result = adapter.wrapOpenAi("hello", "gpt-4");
      assertAll(
          () -> assertEquals("chat.completion", result.path("object").asText()),
          () -> assertEquals("gpt-4", result.path("model").asText()),
          () ->
              assertEquals(
                  "hello", result.path("choices").get(0).path("message").path("content").asText()),
          () ->
              assertEquals(
                  "assistant", result.path("choices").get(0).path("message").path("role").asText()),
          () -> assertEquals("stop", result.path("choices").get(0).path("finish_reason").asText()));
    }

    @Test
    @DisplayName("uses serverName when model is null")
    void nullModelUsesServerName() {
      ObjectNode result = adapter.wrapOpenAi("hi", null);
      assertEquals("private-cluster", result.path("model").asText());
    }

    @Test
    @DisplayName("id field starts with chatcmpl-")
    void idPrefix() {
      ObjectNode result = adapter.wrapOpenAi("x", "m");
      assertTrue(result.path("id").asText().startsWith("chatcmpl-"));
    }
  }

  // ── wrapAnthropic ─────────────────────────────────────────────────────────

  @Nested
  @DisplayName("wrapAnthropic")
  class WrapAnthropic {

    @Test
    @DisplayName("wraps response text in Anthropic format")
    void withModel() {
      ObjectNode result = adapter.wrapAnthropic("the response", "claude-3");
      assertAll(
          () -> assertEquals("message", result.path("type").asText()),
          () -> assertEquals("assistant", result.path("role").asText()),
          () -> assertEquals("claude-3", result.path("model").asText()),
          () -> assertEquals("end_turn", result.path("stop_reason").asText()),
          () -> assertEquals("text", result.path("content").get(0).path("type").asText()),
          () -> assertEquals("the response", result.path("content").get(0).path("text").asText()));
    }

    @Test
    @DisplayName("uses serverName when model is null")
    void nullModelUsesServerName() {
      ObjectNode result = adapter.wrapAnthropic("hi", null);
      assertEquals("private-cluster", result.path("model").asText());
    }

    @Test
    @DisplayName("id field starts with msg_")
    void idPrefix() {
      ObjectNode result = adapter.wrapAnthropic("x", "m");
      assertTrue(result.path("id").asText().startsWith("msg_"));
    }
  }

  // ── buildModelsList ───────────────────────────────────────────────────────

  @Nested
  @DisplayName("buildModelsList")
  class BuildModelsList {

    @Test
    @DisplayName("returns list object with data array")
    void returnsList() {
      ObjectNode result =
          adapter.buildModelsList(
              List.of(
                  new ModelInfo("auto", "General-purpose fast agent"),
                  new ModelInfo("coder", "Code specialist")));
      assertAll(
          () -> assertEquals("list", result.path("object").asText()),
          () -> assertEquals(2, result.path("data").size()),
          () -> assertEquals("auto", result.path("data").get(0).path("id").asText()),
          () -> assertEquals("coder", result.path("data").get(1).path("id").asText()),
          () ->
              assertEquals(
                  "private-cluster", result.path("data").get(0).path("owned_by").asText()));
    }

    @Test
    @DisplayName("returns empty data array when models list is empty")
    void emptyModelsList() {
      ObjectNode result = adapter.buildModelsList(List.of());
      assertEquals(0, result.path("data").size());
    }
  }

  // ── edge cases (mutation testing) ─────────────────────────────────────────

  @Nested
  @DisplayName("edge cases")
  class EdgeCases {

    private final net.blantz.protocol.backend.ToolCall call =
        new net.blantz.protocol.backend.ToolCall("c1", "f", mapper.createObjectNode());

    @Test
    @DisplayName("the last user message with text wins; non-text blocks and odd shapes give none")
    void lastUserContent() throws Exception {
      assertAll(
          () ->
              assertEquals(
                  "",
                  adapter.extractPrompt(
                      mapper.readTree("{\"messages\":{\"a\":1}}"), FormatAdapter.Format.OPENAI)),
          () ->
              assertEquals(
                  "earlier",
                  adapter.extractPrompt(
                      mapper.readTree(
                          "{\"messages\":[{\"role\":\"user\",\"content\":\"earlier\"},"
                              + "{\"role\":\"user\",\"content\":{\"type\":\"text\",\"text\":\"x\"}}]}"),
                      FormatAdapter.Format.OPENAI),
                  "a content object is skipped"),
          () ->
              assertEquals(
                  "a",
                  adapter.extractPrompt(
                      mapper.readTree(
                          "{\"messages\":[{\"role\":\"user\",\"content\":["
                              + "{\"type\":\"text\",\"text\":\"a\"},{\"type\":\"thinking\",\"text\":\"t\"}]}]}"),
                      FormatAdapter.Format.ANTHROPIC)));
    }

    @Test
    @DisplayName("with tool calls, the content is null only when there is no text")
    void openAiCallsContent() {
      assertAll(
          () ->
              assertTrue(
                  adapter
                      .wrapOpenAi(null, "m", List.of(call))
                      .at("/choices/0/message/content")
                      .isNull()),
          () ->
              assertTrue(
                  adapter
                      .wrapOpenAi("", "m", List.of(call))
                      .at("/choices/0/message/content")
                      .isNull()),
          () ->
              assertEquals(
                  "pre",
                  adapter
                      .wrapOpenAi("pre", "m", List.of(call))
                      .at("/choices/0/message/content")
                      .asText()));
    }

    @Test
    @DisplayName("with tool calls, the text block is kept only when there is text")
    void anthropicCallsContent() {
      assertAll(
          () ->
              assertEquals(
                  "tool_use",
                  adapter.wrapAnthropic(null, "m", List.of(call)).at("/content/0/type").asText()),
          () ->
              assertEquals(
                  "tool_use",
                  adapter.wrapAnthropic("", "m", List.of(call)).at("/content/0/type").asText()),
          () ->
              assertEquals(
                  "pre",
                  adapter.wrapAnthropic("pre", "m", List.of(call)).at("/content/0/text").asText()));
    }

    @Test
    @DisplayName("created is the current time in seconds")
    void createdSeconds() {
      final long now = System.currentTimeMillis() / 1000;
      final long created = adapter.wrapOpenAi("x", "m").path("created").asLong();
      assertTrue(Math.abs(created - now) < 60, "created " + created + " vs " + now);
    }
  }
}
