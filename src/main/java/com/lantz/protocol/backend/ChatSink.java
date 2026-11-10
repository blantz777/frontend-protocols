package com.lantz.protocol.backend;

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
