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
package net.blantz.protocol.stream;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ClientDisconnectedException;
import net.blantz.protocol.backend.ToolCall;
import org.jspecify.annotations.Nullable;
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
 *
 * <p>{@link #keepAlive} may be called from another thread while the backend works: it writes the
 * format's keepalive ({@link #writeKeepAlive}) when nothing has been written for a while, so a
 * client with an idle timeout keeps waiting through a long prompt. Writes never interleave. A
 * keepalive that can't be written means the client is gone while the backend is still silent
 * (waiting in a node's queue, or before its first token): the thread running the call is
 * interrupted, so a queued request leaves the queue and a call in progress is abandoned instead of
 * holding a slot for nobody (Ai-router#19).
 */
public abstract class EventWriter implements ChatSink {

  private static final Logger log = LoggerFactory.getLogger(EventWriter.class);

  /** Guards every write, so a keepalive never lands inside another event. */
  private final ReentrantLock lock = new ReentrantLock();

  private volatile boolean ended;
  private volatile boolean opened;
  private volatile long lastWriteNanos;
  private volatile @Nullable Thread caller;
  private volatile boolean calling;
  private volatile boolean gone;
  private @Nullable Integer reportedTokens;
  private @Nullable Integer reportedInputTokens;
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
    lock.lock();
    try {
      open();
      opened = true;
      lastWriteNanos = System.nanoTime();
    } finally {
      lock.unlock();
    }
    caller = Thread.currentThread();
    calling = true;
    try {
      call.call(this);
    } catch (ClientDisconnectedException e) {
      log.debug("Client disconnected: {}", e.getCause() == null ? e : e.getCause().toString());
      return;
    } catch (RuntimeException e) {
      if (gone) {
        log.debug("Client gone; the call stopped: {}", e.toString());
        return;
      }
      log.warn("Chat failed: {}", e.toString(), e);
      finish(messageOf(e));
      return;
    } finally {
      calling = false;
      if (gone) {
        Thread
            .interrupted(); // the interrupt was for the call, not for whoever runs this thread next
      }
    }
    finish(null);
  }

  /**
   * Whether a keepalive found the client gone.
   *
   * @return true once it has
   */
  public boolean clientGone() {
    return gone;
  }

  /** Ends the response: with {@code error} as its error event, or normally when it is null. */
  private void finish(final @Nullable String error) throws IOException {
    lock.lock();
    try {
      if (ended) return;
      ended = true;
      if (error != null) {
        writeError(error);
      } else {
        writeEnd();
      }
    } finally {
      lock.unlock();
    }
  }

  /**
   * Writes the format's keepalive if the response is open, not ended, and nothing has been written
   * for at least {@code idleNanos}. Skips the beat if another write is in progress. A failed write
   * is ignored here: the backend's next event finds the client gone.
   *
   * @param idleNanos how long the response must have been silent
   */
  public final void keepAlive(final long idleNanos) {
    if (!opened || !lock.tryLock()) return;
    try {
      if (ended || System.nanoTime() - lastWriteNanos < idleNanos) return;
      writeKeepAlive();
      lastWriteNanos = System.nanoTime();
    } catch (IOException | IllegalStateException e) {
      log.debug("Keepalive failed, client gone: {}", e.toString());
      gone = true;
      if (calling) Objects.requireNonNull(caller, "set while calling").interrupt();
    } finally {
      lock.unlock();
    }
  }

  @Override
  public final void accept(final ChatEvent event) {
    lock.lock();
    try {
      write(event);
    } finally {
      lastWriteNanos = System.nanoTime();
      lock.unlock();
    }
  }

  private void write(final ChatEvent event) {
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
        reportedInputTokens = c.inputTokens();
        writeToolCalls(c.calls());
      } else if (event instanceof ChatEvent.Error e) {
        ended = true;
        writeError(e.message());
      } else {
        ended = true;
        final ChatEvent.Done done = (ChatEvent.Done) event;
        reportedTokens = done.outputTokens();
        reportedInputTokens = done.inputTokens();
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
   * The prompt's tokens as the backend counted them ({@link ChatEvent.Done} or {@link
   * ChatEvent.ToolCalls}), or {@code null} when it gave none.
   *
   * @return the input token count, or {@code null}
   */
  protected @Nullable Integer inputTokens() {
    return reportedInputTokens;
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
   * Writes the format's keepalive: something the client reads as "still working" and otherwise
   * ignores. The default writes nothing (a format with no such event).
   *
   * @throws IOException if the client is gone
   */
  protected void writeKeepAlive() throws IOException { // NOPMD - optional per format
    // No keepalive in this format.
  }

  /**
   * Writes the normal trailer that ends the answer.
   *
   * @throws IOException if the client is gone
   */
  protected abstract void writeEnd() throws IOException;
}
