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
package net.blantz.protocol.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** What a {@link ChatBackend} hands its {@link ChatSink} while answering, in order. */
public sealed interface ChatEvent
    permits ChatEvent.Text,
        ChatEvent.Progress,
        ChatEvent.ToolUse,
        ChatEvent.ToolCalls,
        ChatEvent.Error,
        ChatEvent.Done {

  /**
   * A piece of the answer. Pieces are concatenated in order; empty pieces are ignored.
   *
   * @param text the piece
   */
  record Text(String text) implements ChatEvent {}

  /**
   * A status message while a long operation (e.g. a multi-minute tool) runs. Not part of the
   * answer: each protocol shows it its own way, or not at all.
   *
   * @param message the human-readable progress message
   */
  record Progress(String message) implements ChatEvent {}

  /**
   * Asks the client to run one of its own tools (Claude Code's {@code tool_use}) and send the
   * result back. Only valid for a request with {@link ChatRequest.Flag#CLIENT_TOOLS}; ends the
   * answer.
   *
   * @param name the tool name as the client knows it (e.g. {@code mcp__server__tool})
   * @param input the tool arguments
   */
  record ToolUse(String name, JsonNode input) implements ChatEvent {}

  /**
   * The model calls one or more of the client's own tools (native tool calling, for a request with
   * {@link ChatRequest#hasClientTools()}); ends the answer. Any {@link Text} before it is the
   * model's text ahead of the calls. Each protocol sends the calls in its own shape (Anthropic
   * {@code tool_use} blocks, OpenAI {@code tool_calls}, Ollama {@code message.tool_calls}).
   *
   * @param calls the calls, in order; never empty
   * @param outputTokens the tokens generated, or {@code null} to let the protocol estimate them
   * @param inputTokens the prompt's tokens as the model counted them, or {@code null} when unknown;
   *     a protocol that reports usage (Anthropic {@code input_tokens}) passes it on, so an agent
   *     client sees how full its context window is
   */
  record ToolCalls(
      List<ToolCall> calls, @Nullable Integer outputTokens, @Nullable Integer inputTokens)
      implements ChatEvent {

    /** Defensive copy. */
    public ToolCalls {
      calls = List.copyOf(calls); // NOPMD - UnusedAssignment
    }

    /**
     * Calls with no prompt token count.
     *
     * @param calls the calls, in order; never empty
     * @param outputTokens the tokens generated, or {@code null}
     */
    public ToolCalls(final List<ToolCall> calls, final @Nullable Integer outputTokens) {
      this(calls, outputTokens, null);
    }
  }

  /**
   * The answer failed; ends it. Shown to the client in the protocol's error shape.
   *
   * @param message the error message
   */
  record Error(String message) implements ChatEvent {}

  /**
   * The answer is complete. Optional: returning from {@link ChatBackend#chat} completes it too.
   *
   * @param outputTokens the tokens generated, or {@code null} to let the protocol estimate them
   * @param inputTokens the prompt's tokens as the model counted them, or {@code null} when unknown
   */
  record Done(@Nullable Integer outputTokens, @Nullable Integer inputTokens) implements ChatEvent {

    /**
     * Complete, with no prompt token count.
     *
     * @param outputTokens the tokens generated, or {@code null}
     */
    public Done(final @Nullable Integer outputTokens) {
      this(outputTokens, null);
    }
  }
}
