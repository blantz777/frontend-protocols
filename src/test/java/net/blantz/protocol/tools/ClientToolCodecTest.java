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
package net.blantz.protocol.tools;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.Arrays;
import java.util.List;
import net.blantz.protocol.backend.Message;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.backend.ToolSpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ClientToolCodec")
class ClientToolCodecTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static JsonNode json(final String text) throws Exception {
    return MAPPER.readTree(text);
  }

  @Test
  @DisplayName("requests without tools decode to NONE")
  void noTools() throws Exception {
    final JsonNode body = json("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
    assertAll(
        () -> assertSame(ClientToolCodec.Decoded.NONE, ClientToolCodec.anthropic(body)),
        () -> assertSame(ClientToolCodec.Decoded.NONE, ClientToolCodec.openAi(body)),
        () -> assertSame(ClientToolCodec.Decoded.NONE, ClientToolCodec.ollama(body)),
        () ->
            assertSame(
                ClientToolCodec.Decoded.NONE,
                ClientToolCodec.anthropic(json("{\"tools\":[{\"name\":\"web_search\"}]}"))),
        () ->
            assertSame(
                ClientToolCodec.Decoded.NONE,
                ClientToolCodec.openAi(
                    json("{\"tools\":[{\"type\":\"function\",\"function\":{}}]}"))));
  }

  @Test
  @DisplayName("Anthropic: string system and content, images, thinking, blocks in tool results")
  void anthropicShapes() throws Exception {
    final ClientToolCodec.Decoded d =
        ClientToolCodec.anthropic(
            json(
                """
                {"system":"Be brief.",
                 "tools":[{"name":"Bash","input_schema":{"type":"object"}}],
                 "messages":[
                   {"role":"user","content":"plain"},
                   {"role":"assistant","content":"plain answer"},
                   {"role":"user","content":[
                     {"type":"text","text":"look"},
                     {"type":"text","text":""},
                     {"type":"image","source":{"type":"base64","data":"QUJD"}},
                     {"type":"image","source":{"type":"url","url":"http://x"}}]},
                   {"role":"assistant","content":[
                     {"type":"thinking","thinking":"hmm"},
                     {"type":"tool_use","name":"Bash","input":"not an object"}]},
                   {"role":"user","content":[
                     {"type":"tool_result","content":["a",{"type":"text","text":"b"},{"type":"image"}]},
                     {"type":"tool_result","tool_use_id":"unknown","content":"c"}]},
                   {"role":"system","content":[{"type":"text","text":"reminder"}]}]}"""));
    final List<Message> m = d.messages();
    assertAll(
        () -> assertEquals("", d.tools().get(0).description()),
        () -> assertEquals(Message.Role.SYSTEM, m.get(0).role()),
        () -> assertEquals("Be brief.", m.get(0).text()),
        () -> assertEquals("plain", m.get(1).text()),
        () -> assertEquals("plain answer", m.get(2).text()),
        () -> assertEquals("look", m.get(3).text()),
        () -> assertEquals(List.of("QUJD"), m.get(3).images()),
        () -> assertEquals("", m.get(4).text()),
        () -> assertNull(m.get(4).toolCalls().get(0).id()),
        () -> assertTrue(m.get(4).toolCalls().get(0).arguments().isEmpty()),
        () -> assertEquals("a\nb", m.get(5).text()),
        () -> assertNull(m.get(5).toolName()),
        () -> assertNull(m.get(6).toolName()),
        () -> assertEquals(Message.Role.SYSTEM, m.get(7).role(), "mid-conversation system"),
        () -> assertEquals("reminder", m.get(7).text()),
        () -> assertEquals(8, m.size(), "a user turn of only tool results adds no user message"));
  }

  @Test
  @DisplayName("OpenAI: developer role, parts, data images, arguments as strings")
  void openAiShapes() throws Exception {
    final ClientToolCodec.Decoded d =
        ClientToolCodec.openAi(
            json(
                """
                {"tools":[{"type":"function","function":{"name":"Read"}}],
                 "messages":[
                   {"role":"developer","content":[{"type":"text","text":"rules"}]},
                   {"role":"user","content":[
                     {"type":"text","text":"see"},
                     {"type":"image_url","image_url":{"url":"data:image/png;base64,QUJD"}},
                     {"type":"image_url","image_url":{"url":"https://x/y.png"}}]},
                   {"role":"assistant","tool_calls":[
                     {"function":{"name":"Read","arguments":"not json"}},
                     {"function":{"name":"Read","arguments":"[1]"}}]},
                   {"role":"tool","content":"r"}]}"""));
    final List<Message> m = d.messages();
    assertAll(
        () -> assertEquals("object", d.tools().get(0).inputSchema().path("type").asText()),
        () -> assertEquals(Message.Role.SYSTEM, m.get(0).role()),
        () -> assertEquals("rules", m.get(0).text()),
        () -> assertEquals(List.of("QUJD"), m.get(1).images()),
        () -> assertEquals("", m.get(2).text()),
        () -> assertTrue(m.get(2).toolCalls().get(0).arguments().isEmpty()),
        () -> assertTrue(m.get(2).toolCalls().get(1).arguments().isEmpty()),
        () -> assertNull(m.get(3).toolCallId()),
        () -> assertNull(m.get(3).toolName()));
  }

  @Test
  @DisplayName("Ollama: images on user messages, tool ids kept")
  void ollamaShapes() throws Exception {
    final ClientToolCodec.Decoded d =
        ClientToolCodec.ollama(
            json(
                """
                {"tools":[{"type":"function","function":{"name":"Read","parameters":"bad"}}],
                 "messages":[
                   {"role":"user","content":"pic","images":["QUJD"]},
                   {"role":"assistant","tool_calls":[{"id":"c1","function":{"name":"Read"}}]},
                   {"role":"tool","tool_call_id":"c1","content":"ok"}]}"""));
    assertAll(
        () -> assertEquals("object", d.tools().get(0).inputSchema().path("type").asText()),
        () -> assertEquals(List.of("QUJD"), d.messages().get(0).images()),
        () -> assertEquals("c1", d.messages().get(1).toolCalls().get(0).id()),
        () -> assertEquals("c1", d.messages().get(2).toolCallId()),
        () -> assertNull(d.messages().get(2).toolName()));
  }

  @Test
  @DisplayName("encoders: ids kept or made, arguments in each format's shape")
  void encoders() throws Exception {
    final List<ToolCall> calls =
        Arrays.asList(
            new ToolCall("call_x", "Read", json("{\"a\":1}")),
            new ToolCall(null, "Bash", null),
            new ToolCall(" ", "Grep", new TextNode("x")));
    final ArrayNode anthropic = ClientToolCodec.anthropicToolUseBlocks(calls);
    final ArrayNode openAi = ClientToolCodec.openAiToolCalls(calls, false);
    final ArrayNode indexed = ClientToolCodec.openAiToolCalls(calls, true);
    final ArrayNode ollama = ClientToolCodec.ollamaToolCalls(calls);
    assertAll(
        () -> assertTrue(anthropic.get(0).path("id").asText().matches("toolu_[0-9a-f]{24}")),
        () -> assertEquals("{}", anthropic.get(1).path("input").toString()),
        () -> assertEquals("call_x", openAi.get(0).path("id").asText()),
        () -> assertTrue(openAi.get(1).path("id").asText().startsWith("call_")),
        () -> assertTrue(openAi.get(2).path("id").asText().startsWith("call_")),
        () -> assertEquals("{\"a\":1}", openAi.get(0).path("function").path("arguments").asText()),
        () -> assertTrue(openAi.get(0).path("index").isMissingNode()),
        () -> assertEquals(2, indexed.get(2).path("index").asInt()),
        () -> assertEquals(1, ollama.get(0).path("function").path("arguments").path("a").asInt()),
        () -> assertEquals(1, ollama.get(1).path("function").path("index").asInt()),
        () -> assertNotEquals(ClientToolCodec.anthropicId(), ClientToolCodec.anthropicId()));
  }

  @Test
  @DisplayName("arguments: objects kept, JSON strings parsed, anything else empty")
  void arguments() throws Exception {
    assertAll(
        () -> assertEquals(1, ClientToolCodec.parseArguments(json("{\"a\":1}")).path("a").asInt()),
        () ->
            assertEquals(
                2, ClientToolCodec.parseArguments(new TextNode("{\"b\":2}")).path("b").asInt()),
        () -> assertTrue(ClientToolCodec.parseArguments(null).isEmpty()),
        () -> assertTrue(ClientToolCodec.parseArguments(json("[1]")).isEmpty()));
  }

  @Test
  @DisplayName("value types: defaults and factories")
  void valueTypes() throws Exception {
    final Message tool = Message.tool("id", "Read", "r");
    final Message nulls = new Message(Message.Role.USER, null, null, null, null, null);
    assertAll(
        () -> assertEquals("", new ToolSpec("t", null, json("{}")).description()),
        () -> assertEquals(Message.Role.TOOL, tool.role()),
        () -> assertEquals("id", tool.toolCallId()),
        () -> assertEquals("", nulls.text()),
        () -> assertTrue(nulls.images().isEmpty()),
        () -> assertTrue(nulls.toolCalls().isEmpty()));
  }

  @Test
  @DisplayName("Anthropic blocks: text joins, other blocks drop, id-less calls stay nameless")
  void anthropicBlockShapes() throws Exception {
    final ClientToolCodec.Decoded d =
        ClientToolCodec.anthropic(
            json(
                """
                {"tools":[{"name":"t","input_schema":{"type":"object"}}],
                 "messages":[
                  {"role":"assistant","content":[{"type":"text","text":"a"},
                    {"type":"thinking","thinking":"hmm"},{"type":"text","text":"b"},
                    {"type":"tool_use","name":"x","input":{"k":1}}]},
                  {"role":"user","content":[{"type":"tool_result","content":"r"}]},
                  {"role":"user","content":[{"type":"image","source":{"type":"base64","data":"d"}}]},
                  {"role":"user","content":[{"type":"text","text":"q"},
                    {"type":"document","source":{"type":"base64","data":"pdf"}}]}]}"""));
    assertEquals(
        List.of(
            Message.assistant("a\nb", List.of(new ToolCall(null, "x", json("{\"k\":1}")))),
            Message.tool(null, null, "r"),
            Message.user("", List.of("d")),
            Message.user("q", List.of())),
        d.messages());
  }

  @Test
  @DisplayName("OpenAI: function schemas are kept, data: URL images only, id-less results nameless")
  void openAiPartShapes() throws Exception {
    final ClientToolCodec.Decoded d =
        ClientToolCodec.openAi(
            json(
                """
                {"tools":[{"type":"function","function":{"name":"f","description":"d",
                   "parameters":{"type":"object","properties":{"a":{"type":"string"}}}}}],
                 "messages":[
                  {"role":"assistant","content":null,"tool_calls":[{"function":{"name":"f","arguments":"{}"}}]},
                  {"role":"tool","content":"r"},
                  {"role":"user","content":[{"type":"text","text":"see"},
                    {"type":"image_url","image_url":{"url":"http://x/a,b"}},
                    {"type":"image_url","image_url":{"url":"data:nocomma"}},
                    {"type":"image_url","image_url":{"url":"data:image/png;base64,AAA"}}]}]}"""));
    assertAll(
        () ->
            assertEquals(
                new ToolSpec(
                    "f",
                    "d",
                    json("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}")),
                d.tools().get(0)),
        () ->
            assertEquals(
                List.of(
                    Message.assistant("", List.of(new ToolCall(null, "f", json("{}")))),
                    Message.tool(null, null, "r"),
                    Message.user("see", List.of("AAA"))),
                d.messages()));
  }
}
