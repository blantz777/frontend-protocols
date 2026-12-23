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
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One chat request, decoded from any wire format into the shape a {@link ChatBackend} answers.
 *
 * @param protocol the wire format it arrived in
 * @param model the model the client named (Claude Code's {@code claude-} picker prefix removed), or
 *     {@code null}
 * @param sessionId the conversation's session id derived from the request, or {@code null} when the
 *     client gives no way to tell conversations apart
 * @param prompt the current user message as plain text (client meta-content such as Claude Code's
 *     {@code <system-reminder>} blocks removed)
 * @param images base64 images attached to the current message, never {@code null}
 * @param history the earlier turns the client sent with this request, oldest first, never {@code
 *     null}; empty for protocols whose history the backend should not use (Anthropic, Gemini)
 * @param historyAuthoritative whether {@code history} is the client's full copy of the conversation
 *     (it resends every turn), so the backend should adopt it — including an empty one, which
 *     starts a new conversation
 * @param stream whether the client reads the answer progressively; when {@code false} the backend
 *     should answer in one piece
 * @param rawBody the unmodified request body (for passthrough), or {@code null}
 * @param flags request properties the backend's routing depends on, never {@code null}
 * @param slashTool the tool a client slash command named (Claude Code's {@code /mcp__…}), or {@code
 *     null}
 * @param toolResult the result of a client-executed tool this request reports, or {@code null}
 * @param tools the tools the client offers and runs itself (native tool calling), never {@code
 *     null}; empty when it sent none
 * @param messages the full conversation as the client sent it (system prompt, tool calls, tool
 *     results), never {@code null}; filled only when {@code tools} is not empty
 */
public record ChatRequest(
    Protocol protocol,
    @Nullable String model,
    @Nullable String sessionId,
    String prompt,
    List<String> images,
    List<ChatTurn> history,
    boolean historyAuthoritative,
    boolean stream,
    @Nullable JsonNode rawBody,
    Set<Flag> flags,
    @Nullable String slashTool,
    @Nullable ToolResult toolResult,
    List<ToolSpec> tools,
    List<Message> messages) {

  /** Request properties the backend's routing depends on. */
  public enum Flag {
    /**
     * A structured-output meta-request (Anthropic {@code output_config.format}, e.g. Claude Code's
     * title generation): answer plainly and quickly, without classifying the prompt.
     */
    STRUCTURED_OUTPUT,
    /**
     * The client executes tools itself: a prompt a tool should answer gets a {@link
     * ChatEvent.ToolUse} instead of the tool's result (Claude Code streaming).
     */
    CLIENT_TOOLS,
    /**
     * A client-internal side request (the Gemini CLI's complexity scorer, Claude Code's progress
     * summary and permission classifier), not part of the user's conversation: keep it out of the
     * conversation's memory and don't run tools for it.
     */
    AUXILIARY
  }

  /**
   * The result of a tool the client ran after a {@link ChatEvent.ToolUse}.
   *
   * @param toolName the tool's bare name (any {@code mcp__server__} prefix removed)
   * @param text the result text
   * @param question the user question that led to the tool call, or {@code null}
   */
  public record ToolResult(@Nullable String toolName, String text, @Nullable String question) {}

  /** Defensive copies; {@code null} collections become empty. */
  public ChatRequest {
    images = images == null ? List.of() : List.copyOf(images); // NOPMD - UnusedAssignment
    history = history == null ? List.of() : List.copyOf(history); // NOPMD - UnusedAssignment
    flags = flags == null ? Set.of() : Set.copyOf(flags); // NOPMD - UnusedAssignment
    tools = tools == null ? List.of() : List.copyOf(tools); // NOPMD - UnusedAssignment
    messages = messages == null ? List.of() : List.copyOf(messages); // NOPMD - UnusedAssignment
  }

  /**
   * Whether the client offered tools it runs itself, so the model may answer with {@link
   * ChatEvent.ToolCalls}.
   *
   * @return {@code true} when {@link #tools()} is not empty
   */
  public boolean hasClientTools() {
    return !tools.isEmpty();
  }

  /**
   * Whether the request has a flag.
   *
   * @param flag the flag
   * @return {@code true} when set
   */
  public boolean has(final Flag flag) {
    return flags.contains(flag);
  }

  /**
   * Starts a request.
   *
   * @param protocol the wire format
   * @param prompt the current user message
   * @return a builder
   */
  public static Builder builder(final Protocol protocol, final String prompt) {
    return new Builder(protocol, prompt);
  }

  /** Builds a {@link ChatRequest}; everything but the protocol and prompt is optional. */
  public static final class Builder {
    private final Protocol protocol;
    private final String prompt;
    private @Nullable String model;
    private @Nullable String sessionId;
    private List<String> images = List.of();
    private List<ChatTurn> history = List.of();
    private boolean historyAuthoritative;
    private boolean stream;
    private @Nullable JsonNode rawBody;
    private final Set<Flag> flags = EnumSet.noneOf(Flag.class);
    private @Nullable String slashTool;
    private @Nullable ToolResult toolResult;
    private List<ToolSpec> tools = List.of();
    private List<Message> messages = List.of();

    private Builder(final Protocol protocol, final String prompt) {
      this.protocol = protocol;
      this.prompt = prompt;
    }

    /**
     * Sets the model.
     *
     * @param value the model, or {@code null}
     * @return this builder
     */
    public Builder model(final @Nullable String value) {
      this.model = value;
      return this;
    }

    /**
     * Sets the session id.
     *
     * @param value the session id, or {@code null}
     * @return this builder
     */
    public Builder sessionId(final @Nullable String value) {
      this.sessionId = value;
      return this;
    }

    /**
     * Sets the current message's images.
     *
     * @param value base64 images
     * @return this builder
     */
    public Builder images(final List<String> value) {
      this.images = value;
      return this;
    }

    /**
     * Sets the earlier turns.
     *
     * @param value the turns, oldest first
     * @param authoritative whether they are the client's full copy of the conversation
     * @return this builder
     */
    public Builder history(final List<ChatTurn> value, final boolean authoritative) {
      this.history = value;
      this.historyAuthoritative = authoritative;
      return this;
    }

    /**
     * Sets whether the client reads the answer progressively.
     *
     * @param value the stream flag
     * @return this builder
     */
    public Builder stream(final boolean value) {
      this.stream = value;
      return this;
    }

    /**
     * Sets the raw request body.
     *
     * @param value the body
     * @return this builder
     */
    public Builder rawBody(final @Nullable JsonNode value) {
      this.rawBody = value;
      return this;
    }

    /**
     * Adds a flag.
     *
     * @param flag the flag
     * @return this builder
     */
    public Builder flag(final Flag flag) {
      flags.add(flag);
      return this;
    }

    /**
     * Sets the slash-command tool.
     *
     * @param value the bare tool name, or {@code null}
     * @return this builder
     */
    public Builder slashTool(final @Nullable String value) {
      this.slashTool = value;
      return this;
    }

    /**
     * Sets the client tool result this request reports.
     *
     * @param value the result, or {@code null}
     * @return this builder
     */
    public Builder toolResult(final @Nullable ToolResult value) {
      this.toolResult = value;
      return this;
    }

    /**
     * Sets the tools the client offers and runs itself, with the full conversation they belong to.
     *
     * @param toolSpecs the tools
     * @param conversation the full conversation, oldest first
     * @return this builder
     */
    public Builder clientTools(final List<ToolSpec> toolSpecs, final List<Message> conversation) {
      this.tools = toolSpecs;
      this.messages = conversation;
      return this;
    }

    /**
     * Builds the request.
     *
     * @return the request
     */
    public ChatRequest build() {
      return new ChatRequest(
          protocol,
          model,
          sessionId,
          prompt,
          images,
          history,
          historyAuthoritative,
          stream,
          rawBody,
          flags,
          slashTool,
          toolResult,
          tools,
          messages);
    }
  }
}
