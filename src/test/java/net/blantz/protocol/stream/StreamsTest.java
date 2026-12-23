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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatException;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.backend.Protocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@DisplayName("Streams")
class StreamsTest {

  private static final ChatRequest REQUEST = ChatRequest.builder(Protocol.OLLAMA, "hi").build();

  private static ChatBackend backend(final Consumer<ChatSink> answer) {
    return new ChatBackend() {
      @Override
      public void chat(final ChatRequest request, final ChatSink sink) {
        answer.accept(sink);
      }

      @Override
      public List<ModelInfo> models() {
        return List.of();
      }

      @Override
      public String defaultModel() {
        return "m";
      }
    };
  }

  @Test
  @DisplayName("collect joins the text, drops progress and stops at Done")
  void collect() {
    final Streams.Reply reply =
        Streams.collect(
            backend(
                s -> {
                  s.text("a");
                  s.accept(new ChatEvent.Text(null));
                  s.progress("working");
                  s.text("b");
                  s.accept(new ChatEvent.Done(3));
                  s.text("late");
                }),
            REQUEST);
    assertAll(() -> assertEquals("ab", reply.text()), () -> assertEquals(3, reply.outputTokens()));
  }

  @Test
  @DisplayName("collect keeps the prompt token count of Done and ToolCalls")
  void collectInputTokens() {
    assertEquals(
        9,
        Streams.collect(backend(s -> s.accept(new ChatEvent.Done(2, 9))), REQUEST).inputTokens());
    final Streams.Reply calls =
        Streams.collect(
            backend(s -> s.accept(new ChatEvent.ToolCalls(java.util.List.of(), 3, 11))), REQUEST);
    assertAll(
        () -> assertEquals(11, calls.inputTokens()),
        () -> assertEquals(3, calls.outputTokens()),
        () -> assertNull(new Streams.Reply("a", 1).inputTokens()),
        () -> assertNull(new Streams.Reply("a", 1, java.util.List.of()).inputTokens()));
  }

  @Test
  @DisplayName("collect without Done has no token count")
  void collectNoDone() {
    assertNull(Streams.collect(backend(s -> s.text("a")), REQUEST).outputTokens());
  }

  @Test
  @DisplayName("collect fails on an Error event or a client tool call")
  void collectFailures() {
    assertAll(
        () ->
            assertEquals(
                "bad",
                assertThrows(
                        ChatException.class,
                        () ->
                            Streams.collect(
                                backend(s -> s.accept(new ChatEvent.Error("bad"))), REQUEST))
                    .getMessage()),
        () ->
            assertThrows(
                ChatException.class,
                () ->
                    Streams.collect(
                        backend(
                            s ->
                                s.accept(
                                    new ChatEvent.ToolUse(
                                        "t", JsonNodeFactory.instance.objectNode()))),
                        REQUEST)));
  }

  @Test
  @DisplayName("an SSE task that hits a gone client still completes the emitter")
  void sseTaskFailure() throws Exception {
    final CountDownLatch done = new CountDownLatch(1);
    final SseEmitter emitter =
        Streams.sse(
            1_000,
            e -> {
              done.countDown();
              throw new IOException("gone");
            });
    assertEquals(true, done.await(5, TimeUnit.SECONDS));
    assertEquals(1_000L, emitter.getTimeout());
  }

  @Test
  @DisplayName("ndjson runs the writer on the response stream")
  void ndjson() throws IOException {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    Streams.ndjson(
            o ->
                new EventWriter() {
                  @Override
                  protected void open() {}

                  @Override
                  protected void writeText(final String text) throws IOException {
                    o.write(text.getBytes(StandardCharsets.UTF_8));
                  }

                  @Override
                  protected void writeProgress(final String message) {}

                  @Override
                  protected void writeToolUse(final ChatEvent.ToolUse toolUse) {}

                  @Override
                  protected void writeToolCalls(
                      final java.util.List<net.blantz.protocol.backend.ToolCall> calls) {}

                  @Override
                  protected void writeError(final String message) {}

                  @Override
                  protected void writeEnd() throws IOException {
                    o.write('.');
                  }
                },
            backend(s -> s.text("hi")),
            REQUEST)
        .writeTo(out);
    assertEquals("hi.", out.toString(StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("the backend's default passthrough is empty")
  void defaultPassthrough() {
    assertEquals(Optional.empty(), backend(s -> {}).passthrough(REQUEST));
  }

  /** Records writes (from any thread) and counts down when the answer ends. */
  private static EventWriter recorder(final List<String> calls, final CountDownLatch ended) {
    return new EventWriter() {
      @Override
      protected void open() {
        calls.add("open");
      }

      @Override
      protected void writeText(final String text) {
        calls.add(text);
      }

      @Override
      protected void writeProgress(final String message) {}

      @Override
      protected void writeToolUse(final ChatEvent.ToolUse toolUse) {}

      @Override
      protected void writeToolCalls(final List<net.blantz.protocol.backend.ToolCall> c) {}

      @Override
      protected void writeError(final String message) {}

      @Override
      protected void writeKeepAlive() {
        calls.add("keepalive");
      }

      @Override
      protected void writeEnd() {
        calls.add("end");
        ended.countDown();
      }
    };
  }

  private static ChatBackend slow(final long millis) {
    return backend(
        s -> {
          try {
            Thread.sleep(millis);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          s.text("hi");
        });
  }

  @Test
  @DisplayName("sse sends keepalives while the backend is silent, and stops when the answer ends")
  void sseKeepAlive() throws Exception {
    final List<String> calls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final CountDownLatch ended = new CountDownLatch(1);
    Streams.sse(5_000, 30, e -> recorder(calls, ended), sink -> slow(300).chat(REQUEST, sink));
    assertEquals(true, ended.await(5, TimeUnit.SECONDS));
    Thread.sleep(150);
    final List<String> seen = List.copyOf(calls);
    assertEquals("open", seen.get(0));
    assertEquals(true, seen.indexOf("hi") > 1, "keepalives before the text: " + seen);
    assertEquals(true, seen.subList(1, seen.indexOf("hi")).stream().allMatch("keepalive"::equals));
    assertEquals(List.of("hi", "end"), seen.subList(seen.indexOf("hi"), seen.size()));
  }

  @Test
  @DisplayName("sse with no keepalive interval sends none")
  void sseNoKeepAlive() throws Exception {
    final List<String> calls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final CountDownLatch ended = new CountDownLatch(1);
    Streams.sse(5_000, 0, e -> recorder(calls, ended), sink -> slow(100).chat(REQUEST, sink));
    assertEquals(true, ended.await(5, TimeUnit.SECONDS));
    assertEquals(List.of("open", "hi", "end"), List.copyOf(calls));
  }

  @Test
  @DisplayName("ndjson sends keepalives while the backend is silent (Ai-router#19), none at 0")
  void ndjsonKeepAlive() throws Exception {
    final List<String> calls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final CountDownLatch ended = new CountDownLatch(1);
    Streams.ndjson(30, out -> recorder(calls, ended), sink -> slow(300).chat(REQUEST, sink))
        .writeTo(new java.io.ByteArrayOutputStream());
    assertEquals(true, ended.await(5, TimeUnit.SECONDS));
    Thread.sleep(150);
    final List<String> seen = List.copyOf(calls);
    assertEquals(true, seen.indexOf("hi") > 1, "keepalives before the text: " + seen);
    assertEquals(true, seen.subList(1, seen.indexOf("hi")).stream().allMatch("keepalive"::equals));
    assertEquals(List.of("hi", "end"), seen.subList(seen.indexOf("hi"), seen.size()));

    final List<String> none = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final CountDownLatch done = new CountDownLatch(1);
    Streams.ndjson(0, out -> recorder(none, done), sink -> slow(100).chat(REQUEST, sink))
        .writeTo(new java.io.ByteArrayOutputStream());
    assertEquals(List.of("open", "hi", "end"), List.copyOf(none));
  }

  @Test
  @DisplayName("a Reply without tool calls has an empty list")
  void replyNullCalls() {
    assertEquals(List.of(), new Streams.Reply("t", null, null, null).toolCalls());
  }

  @Test
  @DisplayName("keepalives come about every interval, not every three intervals")
  void keepAliveRate() throws Exception {
    final List<String> calls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final CountDownLatch ended = new CountDownLatch(1);
    Streams.ndjson(60, out -> recorder(calls, ended), sink -> slow(700).chat(REQUEST, sink))
        .writeTo(new java.io.ByteArrayOutputStream());
    assertEquals(true, ended.await(5, TimeUnit.SECONDS));
    final long beats = List.copyOf(calls).stream().filter("keepalive"::equals).count();
    assertEquals(true, beats >= 5, "keepalives in 700 ms at 60 ms: " + beats);
  }

  @Test
  @DisplayName("sse with no keepalive interval still completes the emitter")
  void sseNoKeepAliveCompletes() throws Exception {
    final List<String> calls = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final CountDownLatch ended = new CountDownLatch(1);
    final SseEmitter emitter =
        Streams.sse(5_000, 0, e -> recorder(calls, ended), sink -> sink.text("hi"));
    assertEquals(true, ended.await(5, TimeUnit.SECONDS));
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    boolean completed = false;
    while (!completed && System.nanoTime() < deadline) {
      try {
        emitter.send("x");
        Thread.sleep(10);
      } catch (IllegalStateException e) {
        completed = true; // "already completed"
      }
    }
    assertEquals(true, completed, "the emitter was completed");
  }

  @Test
  @DisplayName("the keepalive stops when the call ends, even if the answer was never closed")
  void keepAliveStopsWithTheCall() throws Exception {
    final List<String> sseCalls =
        java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    Streams.sse(
        5_000,
        20,
        e -> recorder(sseCalls, new CountDownLatch(1)),
        sink -> {
          awaitBeat(sseCalls);
          throw new net.blantz.protocol.backend.ClientDisconnectedException(null);
        });
    assertSilentAfterCall(sseCalls);

    final List<String> ndCalls =
        java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    Streams.ndjson(
            20,
            out -> recorder(ndCalls, new CountDownLatch(1)),
            sink -> {
              awaitBeat(ndCalls);
              throw new net.blantz.protocol.backend.ClientDisconnectedException(null);
            })
        .writeTo(new java.io.ByteArrayOutputStream());
    assertSilentAfterCall(ndCalls);
  }

  private static void awaitBeat(final List<String> calls) {
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!calls.contains("keepalive") && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
  }

  private static void assertSilentAfterCall(final List<String> calls) throws InterruptedException {
    Thread.sleep(100);
    final int before = List.copyOf(calls).size();
    Thread.sleep(300);
    assertEquals(before, List.copyOf(calls).size(), "no keepalive after the call ended");
    assertEquals(true, calls.contains("keepalive"), "a keepalive was sent while it ran");
  }
}
