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
 * Receives a backend's answer as {@link ChatEvent}s and writes it to the client in the request's
 * wire format.
 *
 * <p>Calls block while the event is written. When the client has gone away the call throws {@link
 * ClientDisconnectedException}; the backend should let it propagate so generation stops. Events
 * after {@link ChatEvent.Done}, {@link ChatEvent.Error} or {@link ChatEvent.ToolUse} are ignored.
 */
@FunctionalInterface
public interface ChatSink {

  /**
   * Writes one event.
   *
   * @param event the event
   * @throws ClientDisconnectedException when the client is gone
   */
  void accept(ChatEvent event);

  /**
   * Writes a piece of the answer.
   *
   * @param text the piece
   */
  default void text(final String text) {
    accept(new ChatEvent.Text(text));
  }

  /**
   * Writes a progress message.
   *
   * @param message the message
   */
  default void progress(final String message) {
    accept(new ChatEvent.Progress(message));
  }
}
