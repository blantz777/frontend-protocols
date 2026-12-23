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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.blantz.protocol.backend.Message;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.backend.ToolSpec;

/**
 * Native tool calling on the wire: decodes the tools a client offers and the full conversation
 * (system prompt, tool calls, tool results) from the Anthropic, OpenAI and Ollama formats into
 * {@link ToolSpec}s and {@link Message}s, and encodes a model's {@link ToolCall}s back into each
 * format's shape.
 *
 * <p>A request with no tools decodes to {@link Decoded#NONE}, and the protocol services keep their
 * plain decoding: tool calling only changes requests that offer tools.
 */
public final class ClientToolCodec {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String TEXT = "text";
  private static final String TYPE = "type";
  private static final String CONTENT = "content";
  private static final String FUNCTION = "function";
  private static final String ROLE = "role";
  private static final String NAME = "name";
  private static final String TOOL_CALLS = "tool_calls";
  private static final String ARGUMENTS = "arguments";

  /**
   * The tools and conversation of a request.
   *
   * @param tools the tools the client offers; empty when it offers none
   * @param messages the full conversation, oldest first; empty when it offers no tools
   */
  public record Decoded(List<ToolSpec> tools, List<Message> messages) {

    /** A request that offers no tools. */
    public static final Decoded NONE = new Decoded(List.of(), List.of());

    /** Defensive copies. */
    public Decoded {
      tools = List.copyOf(tools); // NOPMD - UnusedAssignment
      messages = List.copyOf(messages); // NOPMD - UnusedAssignment
    }
  }

  private ClientToolCodec() {}

  // ── Anthropic Messages ──────────────────────────────────────────────────────

  /**
   * Decodes an Anthropic Messages body: {@code tools[]} ({@code name}, {@code description}, {@code
   * input_schema}; Anthropic's own server tools, which have no schema, are skipped), {@code system}
   * (a string or text blocks) and {@code messages} with {@code text}, {@code image}, {@code
   * tool_use} and {@code tool_result} blocks ({@code thinking} blocks are dropped).
   *
   * @param body the request body
   * @return the tools and conversation, or {@link Decoded#NONE}
   */
  public static Decoded anthropic(final JsonNode body) {
    final List<ToolSpec> tools = new ArrayList<>();
    for (final JsonNode tool : body.path("tools")) {
      if (tool.has("input_schema")) {
        tools.add(
            new ToolSpec(
                tool.path(NAME).asText(),
                tool.path("description").asText(""),
                tool.get("input_schema")));
      }
    }
    if (tools.isEmpty()) return Decoded.NONE;

    final List<Message> messages = new ArrayList<>();
    final String system = blocksText(body.path("system"));
    if (!system.isBlank()) messages.add(Message.system(system));
    final Map<String, String> toolNames = new HashMap<>();
    for (final JsonNode msg : body.path("messages")) {
      final JsonNode content = msg.path(CONTENT);
      final String role = msg.path(ROLE).asText();
      if ("assistant".equals(role)) {
        messages.add(anthropicAssistant(content, toolNames));
      } else if ("system".equals(role)) {
        // Claude Code's mid-conversation system messages (system reminders between turns)
        messages.add(Message.system(blocksText(content)));
      } else {
        anthropicUser(content, toolNames, messages);
      }
    }
    return new Decoded(tools, messages);
  }

  private static Message anthropicAssistant(
      final JsonNode content, final Map<String, String> toolNames) {
    if (content.isTextual()) return Message.assistant(content.asText(), List.of());
    final StringBuilder text = new StringBuilder();
    final List<ToolCall> calls = new ArrayList<>();
    for (final JsonNode block : content) {
      final String type = block.path(TYPE).asText();
      if (TEXT.equals(type)) {
        append(text, block.path(TEXT).asText(""));
      } else if ("tool_use".equals(type)) {
        final String id = block.path("id").asText(null);
        final String name = block.path(NAME).asText();
        if (id != null) toolNames.put(id, name);
        calls.add(new ToolCall(id, name, objectOrEmpty(block.get("input"))));
      }
    }
    return Message.assistant(text.toString(), calls);
  }

  private static void anthropicUser(
      final JsonNode content, final Map<String, String> toolNames, final List<Message> out) {
    if (content.isTextual()) {
      out.add(Message.user(content.asText(), List.of()));
      return;
    }
    final StringBuilder text = new StringBuilder();
    final List<String> images = new ArrayList<>();
    for (final JsonNode block : content) {
      final String type = block.path(TYPE).asText();
      if ("tool_result".equals(type)) {
        final String id = block.path("tool_use_id").asText(null);
        final String result = blocksText(block.path(CONTENT));
        final boolean failed = block.path("is_error").asBoolean(false);
        out.add(Message.tool(id, toolNames.get(id), failed ? "Error: " + result : result));
      } else if (TEXT.equals(type)) {
        append(text, block.path(TEXT).asText(""));
      } else if ("image".equals(type)
          && "base64".equals(block.path("source").path(TYPE).asText())) {
        images.add(block.path("source").path("data").asText());
      }
    }
    if (!text.isEmpty() || !images.isEmpty()) out.add(Message.user(text.toString(), images));
  }

  // ── OpenAI chat completions ─────────────────────────────────────────────────

  /**
   * Decodes an OpenAI chat-completions body: {@code tools[].function} and {@code messages} with
   * {@code system}/{@code developer}, {@code user} (text and {@code data:} image parts), {@code
   * assistant} ({@code tool_calls} with JSON-string arguments) and {@code tool} ({@code
   * tool_call_id}) roles.
   *
   * @param body the request body
   * @return the tools and conversation, or {@link Decoded#NONE}
   */
  public static Decoded openAi(final JsonNode body) {
    final List<ToolSpec> tools = functionTools(body.path("tools"));
    if (tools.isEmpty()) return Decoded.NONE;
    final List<Message> messages = new ArrayList<>();
    final Map<String, String> toolNames = new HashMap<>();
    for (final JsonNode msg : body.path("messages")) {
      final String role = msg.path(ROLE).asText();
      final JsonNode content = msg.path(CONTENT);
      switch (role) {
        case "system", "developer" -> messages.add(Message.system(blocksText(content)));
        case "assistant" -> {
          final List<ToolCall> calls = new ArrayList<>();
          for (final JsonNode call : msg.path(TOOL_CALLS)) {
            final String id = call.path("id").asText(null);
            final String name = call.path(FUNCTION).path(NAME).asText();
            if (id != null) toolNames.put(id, name);
            calls.add(new ToolCall(id, name, parseArguments(call.path(FUNCTION).get(ARGUMENTS))));
          }
          messages.add(Message.assistant(blocksText(content), calls));
        }
        case "tool" -> {
          final String id = msg.path("tool_call_id").asText(null);
          messages.add(Message.tool(id, toolNames.get(id), blocksText(content)));
        }
        default -> messages.add(Message.user(blocksText(content), dataImages(content)));
      }
    }
    return new Decoded(tools, messages);
  }

  // ── Ollama /api/chat ────────────────────────────────────────────────────────

  /**
   * Decodes an Ollama {@code /api/chat} body: {@code tools[].function} and {@code messages} with
   * {@code images}, assistant {@code tool_calls} (object arguments) and {@code tool} messages
   * ({@code tool_name}).
   *
   * @param body the request body
   * @return the tools and conversation, or {@link Decoded#NONE}
   */
  public static Decoded ollama(final JsonNode body) {
    final List<ToolSpec> tools = functionTools(body.path("tools"));
    if (tools.isEmpty()) return Decoded.NONE;
    final List<Message> messages = new ArrayList<>();
    for (final JsonNode msg : body.path("messages")) {
      final String role = msg.path(ROLE).asText();
      final String text = msg.path(CONTENT).asText("");
      switch (role) {
        case "system" -> messages.add(Message.system(text));
        case "assistant" -> {
          final List<ToolCall> calls = new ArrayList<>();
          for (final JsonNode call : msg.path(TOOL_CALLS)) {
            calls.add(
                new ToolCall(
                    call.path("id").asText(null),
                    call.path(FUNCTION).path(NAME).asText(),
                    parseArguments(call.path(FUNCTION).get(ARGUMENTS))));
          }
          messages.add(Message.assistant(text, calls));
        }
        case "tool" ->
            messages.add(
                Message.tool(
                    msg.path("tool_call_id").asText(null),
                    msg.path("tool_name").asText(null),
                    text));
        default -> {
          final List<String> images = new ArrayList<>();
          for (final JsonNode image : msg.path("images")) images.add(image.asText());
          messages.add(Message.user(text, images));
        }
      }
    }
    return new Decoded(tools, messages);
  }

  // ── Encoding ────────────────────────────────────────────────────────────────

  /**
   * A new Anthropic {@code tool_use} id.
   *
   * @return {@code toolu_} and 24 hex digits
   */
  public static String anthropicId() {
    return "toolu_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
  }

  /**
   * The call's own id, or a new OpenAI-style one.
   *
   * @param call the call
   * @return the id
   */
  public static String callId(final ToolCall call) {
    return call.id() != null && !call.id().isBlank()
        ? call.id()
        : "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
  }

  /**
   * Anthropic {@code tool_use} content blocks, each with a new {@code toolu_} id.
   *
   * @param calls the calls
   * @return the blocks
   */
  public static ArrayNode anthropicToolUseBlocks(final List<ToolCall> calls) {
    final ArrayNode blocks = MAPPER.createArrayNode();
    for (final ToolCall call : calls) {
      final ObjectNode block = blocks.addObject().put(TYPE, "tool_use");
      block.put("id", anthropicId()).put(NAME, call.name());
      block.set("input", objectOrEmpty(call.arguments()));
    }
    return blocks;
  }

  /**
   * OpenAI {@code tool_calls} entries (arguments as a JSON string), with an {@code index} for use
   * in a streamed delta.
   *
   * @param calls the calls
   * @param withIndex whether to add each entry's {@code index}
   * @return the entries
   */
  public static ArrayNode openAiToolCalls(final List<ToolCall> calls, final boolean withIndex) {
    final ArrayNode out = MAPPER.createArrayNode();
    for (int i = 0; i < calls.size(); i++) {
      final ToolCall call = calls.get(i);
      final ObjectNode entry = out.addObject();
      if (withIndex) entry.put("index", i);
      entry.put("id", callId(call)).put(TYPE, FUNCTION);
      entry
          .putObject(FUNCTION)
          .put(NAME, call.name())
          .put(ARGUMENTS, json(objectOrEmpty(call.arguments())));
    }
    return out;
  }

  /**
   * Ollama {@code message.tool_calls} entries (arguments as an object).
   *
   * @param calls the calls
   * @return the entries
   */
  public static ArrayNode ollamaToolCalls(final List<ToolCall> calls) {
    final ArrayNode out = MAPPER.createArrayNode();
    for (int i = 0; i < calls.size(); i++) {
      final ToolCall call = calls.get(i);
      final ObjectNode entry = out.addObject().put("id", callId(call));
      final ObjectNode function = entry.putObject(FUNCTION).put("index", i).put(NAME, call.name());
      function.set(ARGUMENTS, objectOrEmpty(call.arguments()));
    }
    return out;
  }

  // ── Helpers ─────────────────────────────────────────────────────────────────

  private static List<ToolSpec> functionTools(final JsonNode tools) {
    final List<ToolSpec> out = new ArrayList<>();
    for (final JsonNode tool : tools) {
      final JsonNode fn = tool.path(FUNCTION);
      if (fn.has(NAME)) {
        final JsonNode schema = fn.get("parameters");
        out.add(
            new ToolSpec(
                fn.path(NAME).asText(),
                fn.path("description").asText(""),
                schema != null && schema.isObject() ? schema : emptySchema()));
      }
    }
    return out;
  }

  private static ObjectNode emptySchema() {
    final ObjectNode schema = MAPPER.createObjectNode().put(TYPE, "object");
    schema.putObject("properties");
    return schema;
  }

  /**
   * A text value, or the text of Anthropic blocks / OpenAI parts, joined with newlines; {@code ""}
   * for a missing or null node.
   */
  private static String blocksText(final JsonNode node) {
    if (node.isTextual()) return node.asText();
    final StringBuilder sb = new StringBuilder();
    for (final JsonNode block : node) {
      if (block.isTextual()) append(sb, block.asText());
      else append(sb, block.path(TEXT).asText(""));
    }
    return sb.toString();
  }

  /** The base64 payloads of OpenAI {@code image_url} parts given as {@code data:} URLs. */
  private static List<String> dataImages(final JsonNode content) {
    final List<String> images = new ArrayList<>();
    for (final JsonNode part : content) {
      final String url = part.path("image_url").path("url").asText("");
      if (url.startsWith("data:") && url.contains(",")) {
        images.add(url.substring(url.indexOf(',') + 1));
      }
    }
    return images;
  }

  /** Arguments given as an object, or as a JSON string (OpenAI); anything else is empty. */
  static JsonNode parseArguments(final JsonNode arguments) {
    if (arguments != null && arguments.isTextual()) {
      try {
        return objectOrEmpty(MAPPER.readTree(arguments.asText()));
      } catch (JsonProcessingException e) {
        return MAPPER.createObjectNode();
      }
    }
    return objectOrEmpty(arguments);
  }

  private static JsonNode objectOrEmpty(final JsonNode node) {
    return node != null && node.isObject() ? node : MAPPER.createObjectNode();
  }

  private static String json(final JsonNode node) {
    try {
      return MAPPER.writeValueAsString(node);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void append(final StringBuilder sb, final String text) {
    if (text.isEmpty()) return;
    if (!sb.isEmpty()) sb.append('\n');
    sb.append(text);
  }
}
