package com.lantz.protocol.backend;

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
