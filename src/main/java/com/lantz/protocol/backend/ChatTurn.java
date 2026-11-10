package com.lantz.protocol.backend;

import java.util.List;

/**
 * One earlier turn of a conversation as the client sent it.
 *
 * @param role {@code "user"} or {@code "assistant"}
 * @param text the turn's text (image parts reduced to their text)
 * @param images base64 images attached to the turn (Ollama's {@code images} field), never {@code
 *     null}
 */
public record ChatTurn(String role, String text, List<String> images) {

  /** Copies {@code images}; {@code null} becomes an empty list. */
  public ChatTurn {
    images = images == null ? List.of() : List.copyOf(images); // NOPMD - UnusedAssignment
  }

  /**
   * A turn without images.
   *
   * @param role {@code "user"} or {@code "assistant"}
   * @param text the turn's text
   */
  public ChatTurn(final String role, final String text) {
    this(role, text, List.of());
  }
}
