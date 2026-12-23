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
