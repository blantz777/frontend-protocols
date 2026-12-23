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

/**
 * The conversation does not fit the model's context window. Every protocol answers it as a request
 * error (HTTP 400) when the response has not started; the message uses Anthropic's wording ({@code
 * prompt is too long: N tokens > M maximum}), which Claude Code reads to compact the conversation.
 */
public class PromptTooLongException extends ChatException {

  private static final long serialVersionUID = 1L;

  /** The prompt's tokens. */
  private final int promptTokens;

  /** The context window. */
  private final int maxTokens;

  /**
   * Creates the exception.
   *
   * @param promptTokens the prompt's tokens
   * @param maxTokens the context window
   */
  public PromptTooLongException(final int promptTokens, final int maxTokens) {
    super("prompt is too long: " + promptTokens + " tokens > " + maxTokens + " maximum");
    this.promptTokens = promptTokens;
    this.maxTokens = maxTokens;
  }

  /**
   * The prompt's tokens.
   *
   * @return the count
   */
  public int promptTokens() {
    return promptTokens;
  }

  /**
   * The context window.
   *
   * @return the window, in tokens
   */
  public int maxTokens() {
    return maxTokens;
  }
}
