package com.lantz.protocol.stream;

import com.lantz.protocol.backend.ChatBackend;
import com.lantz.protocol.backend.ChatEvent;
import com.lantz.protocol.backend.ChatRequest;
import com.lantz.protocol.backend.ChatSink;
import com.lantz.protocol.backend.ClientDisconnectedException;
import com.lantz.protocol.backend.ToolCall;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base of the per-format streaming encoders: a {@link ChatSink} that writes each {@link ChatEvent}
 * to the client as it arrives, and {@link #run} that drives one backend call from the opening bytes
 * to the closing ones.
 *
 * <p>The contract every format shares: the answer ends exactly once — with the format's normal
 * trailer ({@link ChatEvent.Done}, or the backend returning), its tool-use trailer ({@link
 * ChatEvent.ToolUse}), or its in-band error ({@link ChatEvent.Error}, or the backend throwing).
 * Events after the end are ignored. A failed write means the client is gone: the sink throws {@link
 * ClientDisconnectedException}, so the backend stops, and nothing more is written.
 */
public abstract class EventWriter implements ChatSink {

  private static final Logger log = LoggerFactory.getLogger(EventWriter.class);

  private boolean ended;
  private Integer reportedTokens;
  private int textChars;
  private int textEvents;

  /** Creates the writer. */
  protected EventWriter() {}

  /**
   * Opens the response, calls the backend with this writer as its sink, and closes the response the
   * way the answer ended. A backend failure becomes the format's in-band error; a disconnected
   * client ends the call quietly.
   *
   * @param backend the backend
   * @param request the request
   * @throws IOException if writing the opening or the error fails (the client is gone)
   */
  public final void run(final ChatBackend backend, final ChatRequest request) throws IOException {
    run(sink -> backend.chat(request, sink));
  }

  /**
   * Opens the response, runs the call with this writer as its sink, and closes the response the way
   * the answer ended — as {@link #run(ChatBackend, ChatRequest)} does for a chat.
   *
   * @param call the backend call
   * @throws IOException if writing the opening or the error fails (the client is gone)
   */
  public final void run(final BackendCall call) throws IOException {
    open();
    try {
      call.call(this);
    } catch (ClientDisconnectedException e) {
      log.debug("Client disconnected: {}", e.getCause() == null ? e : e.getCause().toString());
      return;
    } catch (RuntimeException e) {
      log.warn("Chat failed: {}", e.toString(), e);
      if (!ended) {
        ended = true;
        writeError(messageOf(e));
      }
      return;
    }
    if (!ended) {
      ended = true;
      writeEnd();
    }
  }

  @Override
  public final void accept(final ChatEvent event) {
    if (ended) return;
    try {
      if (event instanceof ChatEvent.Text t) {
        if (t.text() != null && !t.text().isEmpty()) {
          textEvents++;
          textChars += t.text().length();
          writeText(t.text());
        }
      } else if (event instanceof ChatEvent.Progress p) {
        writeProgress(p.message());
      } else if (event instanceof ChatEvent.ToolUse u) {
        ended = true;
        writeToolUse(u);
      } else if (event instanceof ChatEvent.ToolCalls c) {
        ended = true;
        reportedTokens = c.outputTokens();
        writeToolCalls(c.calls());
      } else if (event instanceof ChatEvent.Error e) {
        ended = true;
        writeError(e.message());
      } else {
        ended = true;
        reportedTokens = ((ChatEvent.Done) event).outputTokens();
        writeEnd();
      }
    } catch (IOException | IllegalStateException e) {
      // IllegalStateException: the emitter already completed (timed out or the client went away).
      ended = true;
      throw new ClientDisconnectedException(e);
    }
  }

  /**
   * The output tokens to report: the backend's count when it gave one ({@link ChatEvent.Done}),
   * else about one per four characters of text.
   *
   * @return the output token count
   */
  protected int outputTokens() {
    return reportedTokens != null ? reportedTokens : textChars / 4;
  }

  /**
   * Whether any non-empty text has been written.
   *
   * @return {@code true} after the first piece of text
   */
  protected boolean hasText() {
    return textEvents > 0;
  }

  /**
   * The message for a failure: its own message, else its type.
   *
   * @param e the failure
   * @return the message
   */
  public static String messageOf(final Throwable e) {
    return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
  }

  /**
   * Writes the response's opening, before any event.
   *
   * @throws IOException if the client is gone
   */
  protected abstract void open() throws IOException;

  /**
   * Writes a non-empty piece of the answer.
   *
   * @param text the piece
   * @throws IOException if the client is gone
   */
  protected abstract void writeText(String text) throws IOException;

  /**
   * Writes a progress message.
   *
   * @param message the message
   * @throws IOException if the client is gone
   */
  protected abstract void writeProgress(String message) throws IOException;

  /**
   * Writes a client tool call and the trailer that ends the answer with it.
   *
   * @param toolUse the tool call
   * @throws IOException if the client is gone
   */
  protected abstract void writeToolUse(ChatEvent.ToolUse toolUse) throws IOException;

  /**
   * Writes the model's calls of the client's own tools (native tool calling) and ends the answer.
   *
   * @param calls the calls, never empty
   * @throws IOException if the client is gone
   */
  protected abstract void writeToolCalls(List<ToolCall> calls) throws IOException;

  /**
   * Writes the format's in-band error, which ends the answer.
   *
   * @param message the error message
   * @throws IOException if the client is gone
   */
  protected abstract void writeError(String message) throws IOException;

  /**
   * Writes the normal trailer that ends the answer.
   *
   * @throws IOException if the client is gone
   */
  protected abstract void writeEnd() throws IOException;
}
