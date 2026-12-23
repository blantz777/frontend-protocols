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
package net.blantz.protocol.golden;

import static net.blantz.protocol.golden.Transcript.assertGolden;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.PromptTooLongException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Golden wire transcripts for {@code POST /v1/messages} (Claude Code) and its side endpoints. */
class AnthropicGoldenTest {

  private final GoldenFixture f = new GoldenFixture();

  private static MockHttpServletRequestBuilder messages(final String body) {
    return post("/v1/messages")
        .contentType(MediaType.APPLICATION_JSON)
        .header("anthropic-version", "2023-06-01")
        .header("X-Claude-Code-Session-Id", "11111111-2222-3333-4444-555555555555")
        .content(body);
  }

  private static String userTurn(final String model, final boolean stream, final String text) {
    return "{\"model\":\""
        + model
        + "\",\"stream\":"
        + stream
        + ",\"max_tokens\":1024,\"messages\":[{\"role\":\"user\",\"content\":"
        + text
        + "}]}";
  }

  private static final String WEATHER = "\"what's the weather in Boston?\"";

  @Test
  void streamPlain() {
    f.fast("Hi", "!");
    assertGolden(
        "anthropic/stream-plain",
        f.mvc(),
        messages(
            userTurn(
                "claude-sonnet-4-6",
                true,
                "[{\"type\":\"text\",\"text\":\"<system-reminder>noise</system-reminder>Hello\"}]")));
    assertEquals(List.of("Hello"), f.fastPrompts, "system reminders are stripped");
    assertEquals(true, f.requests.get(0).has(ChatRequest.Flag.CLIENT_TOOLS));
  }

  @Test
  void streamSpecialist() {
    f.category("code", "Code answer here.");
    assertGolden(
        "anthropic/stream-specialist",
        f.mvc(),
        messages(userTurn("claude-coder", true, "\"Write a loop\"")));
  }

  @Test
  void streamSpecialistDuplicateGetsTheSameAnswer() throws Exception {
    f.category("plan", "The plan.").gateRoutes();
    final MockMvc mvc = f.mvc();
    final MvcResult first =
        mvc.perform(messages(userTurn("claude-planner", true, "\"Plan it\""))).andReturn();
    final MvcResult second =
        mvc.perform(messages(userTurn("claude-planner", true, "\"Plan it\""))).andReturn();
    f.releaseRoutes();
    for (final MvcResult result : List.of(first, second)) {
      result.getAsyncResult(10_000);
      mvc.perform(asyncDispatch(result));
      assertGolden("anthropic/stream-specialist-dedup", Transcript.render(result.getResponse()));
    }
  }

  @Test
  void streamToolUseReplaysTheSameIdForADuplicate() throws Exception {
    f.tool("get_weather_forecast").toolArgs("{\"location\":\"Boston\"}");
    final MockMvc mvc = f.mvc();
    final String first = rawTranscript(mvc, messages(userTurn("claude-sonnet-4-6", true, WEATHER)));
    final String second =
        rawTranscript(mvc, messages(userTurn("claude-sonnet-4-6", true, WEATHER)));
    assertGolden("anthropic/stream-tool-use", Transcript.normalize(first));
    assertEquals(toolId(first), toolId(second));
  }

  @Test
  void streamSlashCommandTool() {
    f.tool(null);
    assertGolden(
        "anthropic/stream-slash-tool",
        f.mvc(),
        messages(
            userTurn(
                "claude-sonnet-4-6",
                true,
                "\"<command-name>/mcp__private-cluster__generate_image</command-name>\\n"
                    + "<command-args>a red fox</command-args>\"")));
  }

  @Test
  void streamSpecialistToolMatchEmitsToolUse() {
    f.category("code").tool("get_weather_forecast").toolArgs("{\"location\":\"Boston\"}");
    assertGolden(
        "anthropic/stream-specialist-tool",
        f.mvc(),
        messages(userTurn("claude-coder", true, WEATHER)));
  }

  private static final String TOOL_RESULT =
      """
      {"model":"claude-sonnet-4-6","stream":%s,"max_tokens":1024,"messages":[
        {"role":"user","content":"what's the weather in Boston?"},
        {"role":"assistant","content":[{"type":"tool_use","id":"toolu_01","name":"mcp__private-cluster__%s","input":{}}]},
        {"role":"user","content":[{"type":"tool_result","tool_use_id":"%s","content":"%s"}]}]}""";

  @Test
  void streamToolResultNarrated() {
    f.fast("Sunny", "!");
    assertGolden(
        "anthropic/stream-tool-result-narrated",
        f.mvc(),
        messages(
            TOOL_RESULT.formatted(
                true, "get_weather_forecast", "toolu_01", "# Weather for Boston\\nSunny, 70F")));
    assertEquals(
        new ChatRequest.ToolResult(
            "get_weather_forecast",
            "# Weather for Boston\nSunny, 70F",
            "what's the weather in Boston?"),
        f.requests.get(0).toolResult());
  }

  @Test
  void streamToolResultVerbatim() {
    assertGolden(
        "anthropic/stream-tool-result-verbatim",
        f.mvc(),
        messages(
            TOOL_RESULT.formatted(
                true,
                "generate_image",
                "toolu_02",
                "Image generated successfully\\nURL: http://x/img.png")));
  }

  @Test
  void streamToolResultDuplicateIsEmpty() {
    final MockMvc mvc = f.mvc();
    final String body =
        TOOL_RESULT.formatted(true, "generate_image", "toolu_03", "Image generated successfully");
    Transcript.of(mvc, messages(body));
    assertGolden("anthropic/stream-tool-result-duplicate", mvc, messages(body));
  }

  @Test
  void nonStreamToolResultNarrated() {
    f.answer("Narrated.");
    assertGolden(
        "anthropic/nonstream-tool-result-narrated",
        f.mvc(),
        messages(
            TOOL_RESULT.formatted(
                false, "get_weather_forecast", "toolu_04", "# Weather for Boston\\nSunny")));
  }

  @Test
  void streamStructuredOutput() {
    f.fast("Title");
    assertGolden(
        "anthropic/stream-structured-output",
        f.mvc(),
        messages(
            """
            {"model":"claude-sonnet-4-6","stream":true,"max_tokens":64,
             "output_config":{"format":{"type":"json_schema"}},
             "messages":[{"role":"user","content":"Name this conversation"}]}"""));
    assertEquals(true, f.requests.get(0).has(ChatRequest.Flag.STRUCTURED_OUTPUT));
  }

  @Test
  void effortOnlyOutputConfigIsNotStructuredOutput() {
    f.fast("Hi");
    assertGolden(
        "anthropic/stream-effort-output-config",
        f.mvc(),
        messages(
            """
            {"model":"claude-sonnet-5","stream":true,"max_tokens":64,
             "output_config":{"effort":"high"},
             "messages":[{"role":"user","content":"Hello"}]}"""));
    assertEquals(false, f.requests.get(0).has(ChatRequest.Flag.STRUCTURED_OUTPUT));
  }

  @Test
  void streamError() {
    f.fastFails(new IllegalStateException("Ollama returned HTTP 500"), "Hi");
    assertGolden(
        "anthropic/stream-error",
        f.mvc(),
        messages(userTurn("claude-sonnet-4-6", true, "\"Hello\"")));
  }

  @Test
  void streamPromptTooLong() {
    f.fastFails(new PromptTooLongException(40_000, 32_768));
    assertGolden(
        "anthropic/stream-prompt-too-long",
        f.mvc(),
        messages(userTurn("claude-sonnet-4-6", true, "\"Hello\"")));
  }

  @Test
  void streamPromptTooLongAfterText() {
    f.fastFails(new PromptTooLongException(40_000, 32_768), "Hi");
    assertGolden(
        "anthropic/stream-prompt-too-long-in-band",
        f.mvc(),
        messages(userTurn("claude-sonnet-4-6", true, "\"Hello\"")));
  }

  @Test
  void nonStreamPromptTooLong() {
    f.fails(new PromptTooLongException(40_000, 32_768));
    assertGolden(
        "anthropic/nonstream-prompt-too-long",
        f.mvc(),
        messages(userTurn("claude-sonnet-4-6", false, "\"Hello\"")));
  }

  @Test
  void nonStream() {
    f.answer("Plain answer.");
    assertGolden(
        "anthropic/nonstream",
        f.mvc(),
        messages(userTurn("claude-sonnet-4-6", false, "\"Hello\"")));
  }

  @Test
  void nonStreamError() {
    f.fails(new IllegalStateException("backend down"));
    assertGolden(
        "anthropic/nonstream-error",
        f.mvc(),
        messages(userTurn("claude-sonnet-4-6", false, "\"Hello\"")));
  }

  @Test
  void countTokens() {
    assertGolden(
        "anthropic/count-tokens",
        f.mvc(),
        post("/v1/messages/count_tokens")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {"system":"You are helpful.","messages":[{"role":"user","content":"Hello there, how are you?"}]}"""));
  }

  @Test
  void modelList() {
    assertGolden(
        "anthropic/models", f.mvc(), get("/v1/models").header("anthropic-version", "2023-06-01"));
  }

  private static String rawTranscript(final MockMvc mvc, final MockHttpServletRequestBuilder req)
      throws Exception {
    MvcResult result = mvc.perform(req).andReturn();
    result.getAsyncResult(10_000);
    result = mvc.perform(asyncDispatch(result)).andReturn();
    return Transcript.renderRaw(result.getResponse());
  }

  private static String toolId(final String transcript) {
    final Matcher m = Pattern.compile("\"id\":\"(toolu_[0-9a-f]+)\"").matcher(transcript);
    return m.find() ? m.group(1) : null;
  }
}
