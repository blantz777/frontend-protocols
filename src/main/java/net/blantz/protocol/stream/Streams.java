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
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatException;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ToolCall;
import org.jspecify.annotations.Nullable;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Runs a backend call as a streamed response — SSE (OpenAI, Anthropic) or NDJSON (Ollama) — or
 * collects it whole for a non-streaming one.
 */
public final class Streams {

  /** Virtual threads: each stream blocks on a model for up to minutes. */
  private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

  /**
   * How long an SSE or NDJSON response may stay silent before it gets a keepalive. A long prompt
   * can keep a model from writing its first token for minutes, and clients give up on a silent
   * stream (Claude Code abandons one after about three minutes and resends it without streaming).
   */
  public static final long KEEPALIVE_MS = 15_000;

  /** Ticks the keepalives; each beat is written on a virtual thread. */
  private static final ScheduledExecutorService TICKER =
      Executors.newSingleThreadScheduledExecutor(
          r -> Thread.ofPlatform().daemon().name("sse-keepalive").unstarted(r));

  private Streams() {}

  /** Writes one SSE response. */
  @FunctionalInterface
  public interface SseTask {
    /**
     * Writes the response.
     *
     * @param emitter the emitter
     * @throws IOException if the client is gone
     */
    void run(SseEmitter emitter) throws IOException;
  }

  /**
   * Streams the backend's answer as SSE, written by the writer {@code writers} makes for the
   * emitter.
   *
   * @param timeoutMs the emitter timeout
   * @param writers makes the format's writer for the emitter
   * @param backend the backend
   * @param request the request
   * @return the emitter to return from the controller
   */
  public static SseEmitter sse(
      final long timeoutMs,
      final Function<SseEmitter, EventWriter> writers,
      final ChatBackend backend,
      final ChatRequest request) {
    return sse(timeoutMs, writers, sink -> backend.chat(request, sink));
  }

  /**
   * Streams any backend call's answer as SSE, written by the writer {@code writers} makes.
   *
   * @param timeoutMs the emitter timeout
   * @param writers makes the format's writer for the emitter
   * @param call the backend call
   * @return the emitter to return from the controller
   */
  public static SseEmitter sse(
      final long timeoutMs,
      final Function<SseEmitter, EventWriter> writers,
      final BackendCall call) {
    return sse(timeoutMs, KEEPALIVE_MS, writers, call);
  }

  /**
   * Streams any backend call's answer as SSE, with a keepalive whenever the response has been
   * silent for {@code keepAliveMs}.
   *
   * @param timeoutMs the emitter timeout
   * @param keepAliveMs the silence before a keepalive; {@code 0} or less sends none
   * @param writers makes the format's writer for the emitter
   * @param call the backend call
   * @return the emitter to return from the controller
   */
  public static SseEmitter sse(
      final long timeoutMs,
      final long keepAliveMs,
      final Function<SseEmitter, EventWriter> writers,
      final BackendCall call) {
    return sse(
        timeoutMs,
        emitter -> {
          final EventWriter writer = writers.apply(emitter);
          final ScheduledFuture<?> beat = keepAlive(writer, keepAliveMs);
          try {
            writer.run(call);
          } finally {
            if (beat != null) beat.cancel(false);
          }
        });
  }

  private static @Nullable ScheduledFuture<?> keepAlive(
      final EventWriter writer, final long keepAliveMs) {
    if (keepAliveMs <= 0) return null;
    final long idle = TimeUnit.MILLISECONDS.toNanos(keepAliveMs);
    final long tick = Math.max(1, keepAliveMs / 3);
    return TICKER.scheduleAtFixedRate(
        () -> EXECUTOR.execute(() -> writer.keepAlive(idle)), tick, tick, TimeUnit.MILLISECONDS);
  }

  /**
   * Starts a backend call on its own (virtual) thread, holding its events until a writer attaches
   * ({@link EarlyStart#attached}), so the caller can look for an immediate failure first.
   *
   * @param call the backend call
   * @return the started call
   */
  public static EarlyStart start(final BackendCall call) {
    return EarlyStart.start(call, EXECUTOR);
  }

  /**
   * Runs an SSE task on its own (virtual) thread and completes the emitter when it returns. A
   * failed write means the client is gone; the emitter is completed either way.
   *
   * @param timeoutMs the emitter timeout
   * @param task writes the response
   * @return the emitter to return from the controller
   */
  public static SseEmitter sse(final long timeoutMs, final SseTask task) {
    final SseEmitter emitter = new SseEmitter(timeoutMs);
    EXECUTOR.execute(
        () -> {
          try {
            task.run(emitter);
          } catch (IOException | IllegalStateException e) {
            // The client went away (or the emitter timed out); nothing left to write.
          }
          emitter.complete();
        });
    return emitter;
  }

  /**
   * Streams the backend's answer as NDJSON on Spring's async response thread.
   *
   * @param writers makes the format's writer for the response stream
   * @param backend the backend
   * @param request the request
   * @return the body to return from the controller
   */
  public static StreamingResponseBody ndjson(
      final Function<OutputStream, EventWriter> writers,
      final ChatBackend backend,
      final ChatRequest request) {
    return ndjson(writers, sink -> backend.chat(request, sink));
  }

  /**
   * Streams any backend call's answer as NDJSON on Spring's async response thread.
   *
   * @param writers makes the format's writer for the response stream
   * @param call the backend call
   * @return the body to return from the controller
   */
  public static StreamingResponseBody ndjson(
      final Function<OutputStream, EventWriter> writers, final BackendCall call) {
    return ndjson(KEEPALIVE_MS, writers, call);
  }

  /**
   * Streams any backend call's answer as NDJSON, with the format's keepalive whenever the response
   * has been silent for {@code keepAliveMs}: as for SSE, a keepalive that can't be written means
   * the client is gone, and the call is interrupted (Ai-router#19).
   *
   * @param keepAliveMs the silence before a keepalive; {@code 0} or less sends none
   * @param writers makes the format's writer for the response stream
   * @param call the backend call
   * @return the body to return from the controller
   */
  public static StreamingResponseBody ndjson(
      final long keepAliveMs,
      final Function<OutputStream, EventWriter> writers,
      final BackendCall call) {
    return out -> {
      final EventWriter writer = writers.apply(out);
      final ScheduledFuture<?> beat = keepAlive(writer, keepAliveMs);
      try {
        writer.run(call);
      } finally {
        if (beat != null) beat.cancel(false);
      }
    };
  }

  /**
   * A complete, non-streamed answer.
   *
   * @param text the answer text
   * @param outputTokens the backend's count of tokens generated, or {@code null}
   * @param toolCalls the model's calls of the client's own tools (native tool calling), never
   *     {@code null}; empty for a plain answer
   * @param inputTokens the backend's count of prompt tokens, or {@code null}
   */
  public record Reply(
      String text,
      @Nullable Integer outputTokens,
      List<ToolCall> toolCalls,
      @Nullable Integer inputTokens) {

    /** Defensive copy; {@code null} tool calls become empty. */
    public Reply {
      toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls); // NOPMD
    }

    /**
     * An answer with no prompt token count.
     *
     * @param text the answer text
     * @param outputTokens the backend's token count, or {@code null}
     * @param toolCalls the model's calls of the client's own tools
     */
    public Reply(
        final String text, final @Nullable Integer outputTokens, final List<ToolCall> toolCalls) {
      this(text, outputTokens, toolCalls, null);
    }

    /**
     * A plain answer, with no tool calls.
     *
     * @param text the answer text
     * @param outputTokens the backend's token count, or {@code null}
     */
    public Reply(final String text, final @Nullable Integer outputTokens) {
      this(text, outputTokens, List.of(), null);
    }
  }

  /**
   * Runs the backend and collects its whole answer, with any native tool calls. Progress is
   * dropped; an {@link ChatEvent.Error}, or a client tool call (which needs a streaming client),
   * fails the call with {@link ChatException}, which the protocol's error handler reports.
   *
   * @param backend the backend
   * @param request the request
   * @return the answer
   */
  public static Reply collect(final ChatBackend backend, final ChatRequest request) {
    return collect(sink -> backend.chat(request, sink));
  }

  /**
   * Runs any backend call and collects its whole answer, as {@link #collect(ChatBackend,
   * ChatRequest)} does for a chat.
   *
   * @param call the backend call
   * @return the answer
   */
  public static Reply collect(final BackendCall call) {
    final StringBuilder text = new StringBuilder();
    final Integer[] tokens = {null, null};
    final boolean[] ended = {false};
    final List<ToolCall> calls = new ArrayList<>();
    call.call(
        event -> {
          if (ended[0]) return;
          if (event instanceof ChatEvent.Text t) {
            if (t.text() != null) text.append(t.text());
          } else if (event instanceof ChatEvent.ToolUse u) {
            throw new ChatException("Tool '" + u.name() + "' needs a streaming client");
          } else if (event instanceof ChatEvent.ToolCalls c) {
            ended[0] = true;
            calls.addAll(c.calls());
            tokens[0] = c.outputTokens();
            tokens[1] = c.inputTokens();
          } else if (event instanceof ChatEvent.Error e) {
            throw new ChatException(e.message());
          } else if (event instanceof ChatEvent.Done d) {
            ended[0] = true;
            tokens[0] = d.outputTokens();
            tokens[1] = d.inputTokens();
          }
          // Progress is not part of the answer.
        });
    return new Reply(text.toString(), tokens[0], calls, tokens[1]);
  }
}
