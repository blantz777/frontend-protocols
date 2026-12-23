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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.Message;
import net.blantz.protocol.backend.ToolCall;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Golden wire transcripts for native tool calling: a client that offers its own tools gets the
 * model's text and tool calls in its own format, and its tools and full conversation (tool calls
 * and tool results included) reach the backend.
 */
class NativeToolCallsGoldenTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final GoldenFixture f = new GoldenFixture();

  private static List<ToolCall> readCall() throws Exception {
    return List.of(
        new ToolCall("call_1", "Read", MAPPER.readTree("{\"file_path\":\"src/App.java\"}")));
  }

  private static List<Message.Role> roles(final ChatRequest request) {
    return request.messages().stream().map(Message::role).toList();
  }

  // ── Anthropic ─────────────────────────────────────────────────────────────

  private static MockHttpServletRequestBuilder anthropic(final boolean stream) {
    return post("/v1/messages")
        .contentType(MediaType.APPLICATION_JSON)
        .header("anthropic-version", "2023-06-01")
        .content(
            """
            {"model":"claude-sonnet-4-6","stream":%s,"max_tokens":1024,
             "system":[{"type":"text","text":"You are a coding agent."}],
             "tools":[{"name":"Read","description":"Read a file",
                       "input_schema":{"type":"object","properties":{"file_path":{"type":"string"}}}},
                      {"type":"web_search_20250305","name":"web_search"}],
             "messages":[
               {"role":"user","content":"What does App.java do?"},
               {"role":"assistant","content":[{"type":"text","text":"Let me look."},
                 {"type":"tool_use","id":"toolu_a","name":"Read","input":{"file_path":"App.java"}}]},
               {"role":"user","content":[{"type":"tool_result","tool_use_id":"toolu_a",
                 "is_error":true,"content":"No such file"}]}]}"""
                .formatted(stream));
  }

  @Test
  void anthropicStream() throws Exception {
    f.nativeCalls("Trying src/.", readCall());
    assertGolden("native-tools/anthropic-stream", f.mvc(), anthropic(true));
    final ChatRequest request = f.requests.get(0);
    assertEquals(1, request.tools().size(), "Anthropic server tools are not client tools");
    assertEquals(
        List.of(Message.Role.SYSTEM, Message.Role.USER, Message.Role.ASSISTANT, Message.Role.TOOL),
        roles(request));
    final Message result = request.messages().get(3);
    assertEquals("Read", result.toolName());
    assertEquals("Error: No such file", result.text());
  }

  @Test
  void anthropicStreamReportsPromptTokens() throws Exception {
    f.nativeCalls(null, readCall()).nativeInputTokens(23_456);
    assertGolden("native-tools/anthropic-stream-usage", f.mvc(), anthropic(true));
  }

  @Test
  void anthropicNonStream() throws Exception {
    f.nativeCalls(null, readCall());
    assertGolden("native-tools/anthropic-nonstream", f.mvc(), anthropic(false));
  }

  // ── OpenAI ────────────────────────────────────────────────────────────────

  private static MockHttpServletRequestBuilder openAi(final boolean stream) {
    return post("/v1/chat/completions")
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
            {"model":"coder","stream":%s,
             "tools":[{"type":"function","function":{"name":"Read","description":"Read a file",
               "parameters":{"type":"object","properties":{"file_path":{"type":"string"}}}}}],
             "messages":[
               {"role":"system","content":"You are a coding agent."},
               {"role":"user","content":"What does App.java do?"},
               {"role":"assistant","content":null,"tool_calls":[{"id":"call_a","type":"function",
                 "function":{"name":"Read","arguments":"{\\"file_path\\":\\"App.java\\"}"}}]},
               {"role":"tool","tool_call_id":"call_a","content":"No such file"}]}"""
                .formatted(stream));
  }

  @Test
  void openAiStream() throws Exception {
    f.nativeCalls("Trying src/.", readCall());
    assertGolden("native-tools/openai-stream", f.mvc(), openAi(true));
    final ChatRequest request = f.requests.get(0);
    assertEquals(
        List.of(Message.Role.SYSTEM, Message.Role.USER, Message.Role.ASSISTANT, Message.Role.TOOL),
        roles(request));
    assertEquals(
        "App.java",
        request.messages().get(2).toolCalls().get(0).arguments().path("file_path").asText());
    assertEquals("Read", request.messages().get(3).toolName());
  }

  @Test
  void openAiNonStream() throws Exception {
    f.nativeCalls(null, readCall());
    assertGolden("native-tools/openai-nonstream", f.mvc(), openAi(false));
  }

  // ── Ollama ────────────────────────────────────────────────────────────────

  private static MockHttpServletRequestBuilder ollama(final boolean stream) {
    return post("/api/chat")
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            """
            {"model":"coder","stream":%s,
             "tools":[{"type":"function","function":{"name":"Read","description":"Read a file",
               "parameters":{"type":"object","properties":{"file_path":{"type":"string"}}}}}],
             "messages":[
               {"role":"system","content":"You are a coding agent."},
               {"role":"user","content":"What does App.java do?"},
               {"role":"assistant","content":"","tool_calls":[
                 {"function":{"name":"Read","arguments":{"file_path":"App.java"}}}]},
               {"role":"tool","tool_name":"Read","content":"No such file"}]}"""
                .formatted(stream));
  }

  @Test
  void ollamaStream() throws Exception {
    f.nativeCalls("Trying src/.", readCall());
    assertGolden("native-tools/ollama-stream", f.mvc(), ollama(true));
    final ChatRequest request = f.requests.get(0);
    assertEquals(
        List.of(Message.Role.SYSTEM, Message.Role.USER, Message.Role.ASSISTANT, Message.Role.TOOL),
        roles(request));
    assertEquals("Read", request.messages().get(3).toolName());
  }

  @Test
  void ollamaNonStream() throws Exception {
    f.nativeCalls(null, readCall());
    assertGolden("native-tools/ollama-nonstream", f.mvc(), ollama(false));
  }
}
