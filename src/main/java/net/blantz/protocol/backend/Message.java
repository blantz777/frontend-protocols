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

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One message of the full conversation a tool-using client sends ({@link ChatRequest#messages()}):
 * unlike {@link ChatTurn}, it keeps the system prompt, the assistant's tool calls and the tool
 * results, which a model needs to carry on an agent loop.
 *
 * @param role who wrote it
 * @param text the message text (for {@link Role#TOOL}, the tool's result); never {@code null}
 * @param images base64 images attached to it, never {@code null}
 * @param toolCalls the tool calls an assistant message made, never {@code null}
 * @param toolCallId for a {@link Role#TOOL} message, the id of the call it answers, or {@code null}
 * @param toolName for a {@link Role#TOOL} message, the name of the tool that ran, or {@code null}
 */
public record Message(
    Role role,
    String text,
    List<String> images,
    List<ToolCall> toolCalls,
    @Nullable String toolCallId,
    @Nullable String toolName) {

  /** Who wrote a message. */
  public enum Role {
    /** The client's system prompt. */
    SYSTEM,
    /** The user. */
    USER,
    /** The model. */
    ASSISTANT,
    /** A tool result the client reports. */
    TOOL
  }

  /** Defensive copies; {@code null} text and collections become empty. */
  public Message {
    text = text == null ? "" : text; // NOPMD - UnusedAssignment
    images = images == null ? List.of() : List.copyOf(images); // NOPMD - UnusedAssignment
    toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls); // NOPMD - UnusedAssignment
  }

  /**
   * A system message.
   *
   * @param text the system prompt
   * @return the message
   */
  public static Message system(final String text) {
    return new Message(Role.SYSTEM, text, List.of(), List.of(), null, null);
  }

  /**
   * A user message.
   *
   * @param text the text
   * @param images base64 images, or {@code null}
   * @return the message
   */
  public static Message user(final String text, final List<String> images) {
    return new Message(Role.USER, text, images, List.of(), null, null);
  }

  /**
   * An assistant message.
   *
   * @param text the text
   * @param toolCalls the tool calls it made, or {@code null}
   * @return the message
   */
  public static Message assistant(final String text, final List<ToolCall> toolCalls) {
    return new Message(Role.ASSISTANT, text, List.of(), toolCalls, null, null);
  }

  /**
   * A tool result.
   *
   * @param toolCallId the id of the call it answers, or {@code null}
   * @param toolName the tool's name, or {@code null}
   * @param text the result
   * @return the message
   */
  public static Message tool(
      final String toolCallId, final @Nullable String toolName, final String text) {
    return new Message(Role.TOOL, text, List.of(), List.of(), toolCallId, toolName);
  }
}
