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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.tools.ClientToolCodec;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Reads prompts, models and ids from Anthropic, OpenAI and Ollama request bodies and wraps complete
 * (non-streamed) answers in the OpenAI and Anthropic response formats.
 *
 * <p>Stateless apart from the server name used when a response names no model.
 *
 * <p>Incoming formats: POST /v1/chat/completions — OpenAI POST /v1/messages — Anthropic POST
 * /ollama/api/chat — Ollama
 */
@Component
public class FormatAdapter {

  private final String serverName;

  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates a {@code FormatAdapter}.
   *
   * @param serverName names the owner in model lists, and the model of a response to a request that
   *     named none ({@code mcp.server.name}, default {@code private-cluster})
   */
  public FormatAdapter(@Value("${mcp.server.name:private-cluster}") final String serverName) {
    this.serverName = serverName;
  }

  /** Wire formats supported by this adapter. */
  public enum Format {
    /** OpenAI {@code /v1/chat/completions} wire format. */
    OPENAI,
    /** Anthropic {@code /v1/messages} wire format. */
    ANTHROPIC,
    /** Ollama {@code /api/chat} wire format. */
    OLLAMA
  }

  // ── Inbound normalisation ─────────────────────────────────────────────────

  /**
   * Extracts the last user message from any supported wire format as a plain string.
   *
   * @param body the parsed request body
   * @param format the wire format of the request
   * @return the last user message text, or an empty string if not found
   */
  public String extractPrompt(JsonNode body, Format format) {
    return switch (format) {
      case OPENAI, OLLAMA -> extractLastUserContent(body.path("messages"));
      case ANTHROPIC -> {
        JsonNode messages = body.path("messages");
        yield extractLastUserContent(messages);
      }
    };
  }

  /**
   * Extracts the conversation id from an OpenAI-format body (used for OpenWebUI session ID).
   *
   * @param body the parsed request body
   * @return the conversation ID, or {@code null} if absent
   */
  public String extractConversationId(JsonNode body) {
    return body.path("id").asText(null);
  }

  /**
   * Extracts the model hint from the request body, if present.
   *
   * @param body the parsed request body
   * @return the model name string, or {@code null} if absent
   */
  public String extractModel(JsonNode body) {
    return body.path("model").asText(null);
  }

  // ── Outbound wrapping ─────────────────────────────────────────────────────

  /**
   * Wraps a plain text response in the OpenAI chat completions format.
   *
   * @param responseText the assistant's reply text
   * @param model the model name to embed in the response
   * @return an OpenAI-format {@code chat.completion} object
   */
  /**
   * A non-streamed OpenAI completion that ends with the model's calls of the client's tools: {@code
   * message.tool_calls}, {@code content} {@code null} when there is no text, {@code finish_reason:
   * tool_calls}. With no calls it is {@link #wrapOpenAi(String, String)}.
   *
   * @param responseText the text before the calls
   * @param model the model
   * @param calls the tool calls
   * @return the completion
   */
  public ObjectNode wrapOpenAi(String responseText, @Nullable String model, List<ToolCall> calls) {
    final ObjectNode root = wrapOpenAi(responseText, model);
    if (calls.isEmpty()) return root;
    final ObjectNode choice = (ObjectNode) root.get("choices").get(0);
    final ObjectNode message = (ObjectNode) choice.get("message");
    if (responseText == null || responseText.isEmpty()) message.putNull("content");
    message.set("tool_calls", ClientToolCodec.openAiToolCalls(calls, false));
    choice.put("finish_reason", "tool_calls");
    return root;
  }

  /**
   * {@link #wrapOpenAi(String, String, List)} with the backend's token counts in {@code usage}
   * ({@code 0} for a count it doesn't know).
   *
   * @param responseText the text before the calls
   * @param model the model
   * @param calls the tool calls
   * @param outputTokens tokens generated, or {@code null}
   * @param inputTokens prompt tokens, or {@code null}
   * @return the completion
   */
  public ObjectNode wrapOpenAi(
      String responseText,
      @Nullable String model,
      List<ToolCall> calls,
      @Nullable Integer outputTokens,
      @Nullable Integer inputTokens) {
    final ObjectNode root = wrapOpenAi(responseText, model, calls);
    final int in = inputTokens == null ? 0 : inputTokens;
    final int out = outputTokens == null ? 0 : outputTokens;
    ((ObjectNode) root.get("usage"))
        .put("prompt_tokens", in)
        .put("completion_tokens", out)
        .put("total_tokens", in + out);
    return root;
  }

  public ObjectNode wrapOpenAi(String responseText, @Nullable String model) {
    ObjectNode root = mapper.createObjectNode();
    root.put("id", "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
    root.put("object", "chat.completion");
    root.put("created", System.currentTimeMillis() / 1000);
    root.put("model", model != null ? model : serverName);

    ObjectNode message = mapper.createObjectNode();
    message.put("role", "assistant");
    message.put("content", responseText);

    ObjectNode choice = mapper.createObjectNode();
    choice.put("index", 0);
    choice.set("message", message);
    choice.put("finish_reason", "stop");

    ArrayNode choices = mapper.createArrayNode();
    choices.add(choice);
    root.set("choices", choices);

    ObjectNode usage = mapper.createObjectNode();
    usage.put("prompt_tokens", 0);
    usage.put("completion_tokens", 0);
    usage.put("total_tokens", 0);
    root.set("usage", usage);

    return root;
  }

  /**
   * Wraps a plain text response in the Anthropic messages format.
   *
   * @param responseText the assistant's reply text
   * @param model the model name to embed in the response
   * @return an Anthropic-format {@code message} object
   */
  /**
   * A non-streamed Anthropic message that ends with the model's calls of the client's tools: the
   * text (if any) as a {@code text} block, then one {@code tool_use} block per call, {@code
   * stop_reason: tool_use}. With no calls it is {@link #wrapAnthropic(String, String)}.
   *
   * @param responseText the text before the calls
   * @param model the model
   * @param calls the tool calls
   * @return the message
   */
  public ObjectNode wrapAnthropic(
      String responseText, @Nullable String model, List<ToolCall> calls) {
    final ObjectNode root = wrapAnthropic(responseText, model);
    if (calls.isEmpty()) return root;
    final ArrayNode content = (ArrayNode) root.get("content");
    if (responseText == null || responseText.isEmpty()) content.removeAll();
    content.addAll(ClientToolCodec.anthropicToolUseBlocks(calls));
    root.put("stop_reason", "tool_use");
    return root;
  }

  /**
   * {@link #wrapAnthropic(String, String, List)} with the backend's token counts in {@code usage}
   * ({@code 0} for a count it doesn't know).
   *
   * @param responseText the text before the calls
   * @param model the model
   * @param calls the tool calls
   * @param outputTokens tokens generated, or {@code null}
   * @param inputTokens prompt tokens, or {@code null}
   * @return the message
   */
  public ObjectNode wrapAnthropic(
      String responseText,
      @Nullable String model,
      List<ToolCall> calls,
      @Nullable Integer outputTokens,
      @Nullable Integer inputTokens) {
    final ObjectNode root = wrapAnthropic(responseText, model, calls);
    ((ObjectNode) root.get("usage"))
        .put("input_tokens", inputTokens == null ? 0 : inputTokens)
        .put("output_tokens", outputTokens == null ? 0 : outputTokens);
    return root;
  }

  public ObjectNode wrapAnthropic(String responseText, @Nullable String model) {
    ObjectNode root = mapper.createObjectNode();
    root.put("id", "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
    root.put("type", "message");
    root.put("role", "assistant");
    root.put("model", model != null ? model : serverName);
    root.put("stop_reason", "end_turn");
    root.putNull("stop_sequence");

    ObjectNode textBlock = mapper.createObjectNode();
    textBlock.put("type", "text");
    textBlock.put("text", responseText);

    ArrayNode content = mapper.createArrayNode();
    content.add(textBlock);
    root.set("content", content);

    ObjectNode usage = mapper.createObjectNode();
    usage.put("input_tokens", 0);
    usage.put("output_tokens", 0);
    root.set("usage", usage);

    return root;
  }

  // ── /v1/models list ───────────────────────────────────────────────────────

  /**
   * Builds the OpenAI-format {@code GET /v1/models} response.
   *
   * @param models the models to list
   * @return the OpenAI-format model list object
   */
  public ObjectNode buildModelsList(final List<ModelInfo> models) {
    ObjectNode root = mapper.createObjectNode();
    root.put("object", "list");
    ArrayNode data = mapper.createArrayNode();
    for (ModelInfo entry : models) {
      ObjectNode model = mapper.createObjectNode();
      model.put("id", entry.id());
      model.put("object", "model");
      model.put("created", 0);
      model.put("owned_by", serverName);
      model.put("description", entry.id());
      data.add(model);
    }
    root.set("data", data);
    return root;
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  private String extractLastUserContent(JsonNode messages) {
    if (!messages.isArray()) return "";
    for (int i = messages.size() - 1; i >= 0; i--) {
      JsonNode msg = messages.get(i);
      if ("user".equals(msg.path("role").asText(""))) {
        JsonNode content = msg.path("content");
        if (content.isTextual()) return content.asText();
        if (content.isArray()) {
          StringBuilder sb = new StringBuilder();
          for (JsonNode block : content) {
            if ("text".equals(block.path("type").asText("")))
              sb.append(block.path("text").asText(""));
          }
          return sb.toString();
        }
      }
    }
    return "";
  }
}
