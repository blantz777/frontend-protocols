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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ClientDisconnectedException;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.backend.Protocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("EventWriter")
class EventWriterTest {

  /** Records what the base class asks it to write; can fail a given write. */
  private static class Recorder extends EventWriter {
    final List<String> calls = new ArrayList<>();
    String failOn;
    RuntimeException failWith;

    private void call(final String what) throws IOException {
      calls.add(what);
      if (what.startsWith(String.valueOf(failOn))) {
        if (failWith != null) throw failWith;
        throw new IOException("gone");
      }
    }

    @Override
    protected void open() throws IOException {
      call("open");
    }

    @Override
    protected void writeText(final String text) throws IOException {
      call("text:" + text);
    }

    @Override
    protected void writeProgress(final String message) throws IOException {
      call("progress:" + message);
    }

    @Override
    protected void writeToolUse(final ChatEvent.ToolUse toolUse) throws IOException {
      call("tool:" + toolUse.name());
    }

    @Override
    protected void writeToolCalls(final List<net.blantz.protocol.backend.ToolCall> calls)
        throws IOException {
      call("calls:" + calls.size() + ":" + outputTokens());
    }

    @Override
    protected void writeError(final String message) throws IOException {
      call("error:" + message);
    }

    @Override
    protected void writeEnd() throws IOException {
      call("end:" + outputTokens() + ":" + hasText());
    }

    @Override
    protected void writeKeepAlive() throws IOException {
      super.writeKeepAlive();
      call("keepalive");
    }
  }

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

  private static final ChatRequest REQUEST = ChatRequest.builder(Protocol.OPENAI, "hi").build();

  private final Recorder w = new Recorder();

  @Test
  @DisplayName("text, progress, then the normal end with an estimated token count")
  void normalEnd() throws IOException {
    w.run(
        backend(
            s -> {
              s.text("abcd");
              s.text("");
              s.accept(new ChatEvent.Text(null));
              s.progress("p");
              s.text("efgh");
            }),
        REQUEST);
    assertEquals(List.of("open", "text:abcd", "progress:p", "text:efgh", "end:2:true"), w.calls);
  }

  @Test
  @DisplayName("Done ends the answer with the backend's count; later events are ignored")
  void doneEnds() throws IOException {
    w.run(
        backend(
            s -> {
              s.accept(new ChatEvent.Done(7));
              s.text("late");
            }),
        REQUEST);
    assertEquals(List.of("open", "end:7:false"), w.calls);
  }

  @Test
  @DisplayName("Done without a count estimates it")
  void doneWithoutCount() throws IOException {
    w.run(backend(s -> s.accept(new ChatEvent.Done(null))), REQUEST);
    assertEquals(List.of("open", "end:0:false"), w.calls);
  }

  @Test
  @DisplayName("a tool call ends the answer")
  void toolUseEnds() throws IOException {
    w.run(
        backend(
            s -> {
              s.accept(new ChatEvent.ToolUse("t", JsonNodeFactory.instance.objectNode()));
              s.accept(new ChatEvent.Error("late"));
            }),
        REQUEST);
    assertEquals(List.of("open", "tool:t"), w.calls);
  }

  @Test
  @DisplayName("an Error event ends the answer in-band")
  void errorEventEnds() throws IOException {
    w.run(backend(s -> s.accept(new ChatEvent.Error("bad"))), REQUEST);
    assertEquals(List.of("open", "error:bad"), w.calls);
  }

  @Test
  @DisplayName("a thrown failure becomes the in-band error, with the type when unnamed")
  void thrownFailure() throws IOException {
    w.run(
        backend(
            s -> {
              throw new IllegalStateException();
            }),
        REQUEST);
    assertEquals(List.of("open", "error:IllegalStateException"), w.calls);
  }

  @Test
  @DisplayName("a failure after the answer ended writes nothing more")
  void failureAfterEnd() throws IOException {
    w.run(
        backend(
            s -> {
              s.accept(new ChatEvent.Done(1));
              throw new IllegalStateException("late");
            }),
        REQUEST);
    assertEquals(List.of("open", "end:1:false"), w.calls);
  }

  @Test
  @DisplayName("a failed write throws ClientDisconnectedException and stops writing")
  void disconnect() throws IOException {
    w.failOn = "text:b";
    final List<Boolean> rethrown = new ArrayList<>();
    w.run(
        backend(
            s -> {
              s.text("a");
              try {
                s.text("b");
              } catch (ClientDisconnectedException e) {
                rethrown.add(true);
                throw e;
              }
            }),
        REQUEST);
    assertAll(
        () -> assertEquals(List.of("open", "text:a", "text:b"), w.calls),
        () -> assertEquals(List.of(true), rethrown));
  }

  @Test
  @DisplayName("an emitter that already completed counts as a disconnect")
  void completedEmitter() {
    w.failOn = "text";
    w.failWith = new IllegalStateException("completed");
    assertThrows(ClientDisconnectedException.class, () -> w.accept(new ChatEvent.Text("x")));
    w.accept(new ChatEvent.Text("ignored after the disconnect"));
    assertEquals(List.of("text:x"), w.calls);
  }

  @Test
  @DisplayName("messageOf uses the message, else the type")
  void messageOf() {
    assertAll(
        () -> assertEquals("m", EventWriter.messageOf(new IllegalStateException("m"))),
        () -> assertEquals("IOException", EventWriter.messageOf(new IOException())));
  }

  @Test
  @DisplayName("the disconnect exception keeps its cause")
  void disconnectCause() {
    final IOException cause = new IOException("x");
    final ClientDisconnectedException e = new ClientDisconnectedException(cause);
    assertAll(
        () -> assertEquals(cause, e.getCause()),
        () -> assertTrue(e.getMessage().contains("disconnected")),
        () -> assertFalse(w.hasText()));
  }

  @Test
  @DisplayName("keepAlive writes only while open, silent long enough, and not ended")
  void keepAlive() throws IOException {
    w.keepAlive(0);
    assertEquals(List.of(), w.calls, "not open yet");
    w.run(
        backend(
            s -> {
              w.keepAlive(0);
              w.keepAlive(Long.MAX_VALUE);
              s.text("a");
            }),
        REQUEST);
    w.keepAlive(0);
    assertEquals(List.of("open", "keepalive", "text:a", "end:0:true"), w.calls);
  }

  @Test
  @DisplayName("keepAlive skips a beat while another thread is writing; a failed beat is ignored")
  void keepAliveBusyOrFailing() throws IOException {
    final List<String> fromOther = new ArrayList<>();
    final Recorder busy =
        new Recorder() {
          @Override
          protected void writeText(final String text) throws IOException {
            final Thread other = Thread.ofVirtual().start(() -> keepAlive(0));
            try {
              other.join();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            fromOther.add(String.join(",", calls));
            super.writeText(text);
          }
        };
    busy.run(backend(s -> s.text("a")), REQUEST);
    assertEquals(List.of("open"), fromOther, "no keepalive while the text was being written");

    final Recorder failing = new Recorder();
    failing.failOn = "keepalive";
    failing.run(
        backend(
            s -> {
              failing.keepAlive(0);
              failing.failWith = new IllegalStateException("completed");
              failing.keepAlive(0);
              failing.failOn = null;
              s.text("b");
            }),
        REQUEST);
    assertEquals(List.of("open", "keepalive", "keepalive", "text:b", "end:0:true"), failing.calls);
  }

  @Test
  @DisplayName(
      "a keepalive that finds the client gone interrupts a waiting call; nothing more is written")
  void keepAliveFindsTheClientGone() throws Exception {
    final Recorder w = new Recorder();
    final java.util.concurrent.CountDownLatch waiting = new java.util.concurrent.CountDownLatch(1);
    final java.util.concurrent.atomic.AtomicBoolean interrupted =
        new java.util.concurrent.atomic.AtomicBoolean();
    final Thread beat =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    waiting.await();
                  } catch (InterruptedException e) {
                    return;
                  }
                  w.failOn = "keepalive";
                  w.keepAlive(0);
                });
    w.run(
        backend(
            sink -> {
              waiting.countDown();
              try {
                Thread.sleep(30_000); // a request waiting in a node's queue
              } catch (InterruptedException e) {
                interrupted.set(true);
                throw new IllegalStateException("Interrupted while waiting for a slot", e);
              }
            }),
        REQUEST);
    beat.join();

    assertTrue(interrupted.get(), "the call was interrupted");
    assertTrue(w.clientGone());
    assertEquals(List.of("open", "keepalive"), w.calls, "no error written to a gone client");
    assertFalse(Thread.currentThread().isInterrupted(), "the interrupt doesn't leak");
  }

  @Test
  @DisplayName("the default keepalive writes nothing")
  void defaultKeepAlive() throws IOException {
    final List<String> calls = new ArrayList<>();
    final EventWriter plain =
        new EventWriter() {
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
          protected void writeEnd() {
            calls.add("end");
          }
        };
    plain.run(
        backend(
            s -> {
              plain.keepAlive(0);
              s.text("x");
            }),
        REQUEST);
    assertEquals(List.of("open", "x", "end"), calls);
  }

  @Test
  @DisplayName("a finished answer leaves the client not gone and the writer unlocked")
  void finishedState() throws Exception {
    w.run(backend(s -> s.text("a")), REQUEST);
    final Thread late = Thread.ofVirtual().start(() -> w.accept(new ChatEvent.Text("late")));
    assertAll(
        () -> assertFalse(w.clientGone()),
        () -> assertTrue(late.join(java.time.Duration.ofSeconds(5)), "a later event isn't blocked"),
        () -> assertEquals(List.of("open", "text:a", "end:0:true"), w.calls));
  }

  @Test
  @DisplayName("keepAlive waits for the full silence, measured from the last write")
  void keepAliveSilence() throws IOException {
    w.run(
        backend(
            s -> {
              w.keepAlive(java.util.concurrent.TimeUnit.SECONDS.toNanos(1));
              s.text("a");
            }),
        REQUEST);
    assertEquals(List.of("open", "text:a", "end:0:true"), w.calls);
  }

  @Test
  @DisplayName("the call's own interrupt is left alone when the client is still there")
  void ownInterruptKept() throws IOException {
    w.run(
        backend(
            s -> {
              s.text("a");
              Thread.currentThread().interrupt();
            }),
        REQUEST);
    assertTrue(Thread.interrupted(), "the call's interrupt is still set");
  }

  @Test
  @DisplayName("the keepalive's interrupt is cleared once the call stops, even if the call kept it")
  void keepAliveInterruptCleared() throws Exception {
    final Recorder w = new Recorder();
    final java.util.concurrent.CountDownLatch waiting = new java.util.concurrent.CountDownLatch(1);
    final Thread beat =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    waiting.await();
                  } catch (InterruptedException e) {
                    return;
                  }
                  w.failOn = "keepalive";
                  w.keepAlive(0);
                });
    w.run(
        backend(
            sink -> {
              waiting.countDown();
              final long deadline = System.nanoTime() + 5_000_000_000L;
              while (!Thread.currentThread().isInterrupted() && System.nanoTime() < deadline) {
                Thread.onSpinWait();
              }
              throw new IllegalStateException("stopped");
            }),
        REQUEST);
    beat.join();
    assertTrue(w.clientGone());
    assertFalse(Thread.interrupted(), "the interrupt doesn't leak");
  }

  @Test
  @DisplayName("a failed keepalive after the call stopped marks the client gone, interrupts nobody")
  void keepAliveAfterCallStopped() throws Exception {
    final Recorder w = new Recorder();
    w.run(
        sink -> {
          throw new ClientDisconnectedException(null);
        });
    w.failOn = "keepalive";
    w.keepAlive(0);
    assertTrue(w.clientGone());
    assertFalse(Thread.currentThread().isInterrupted(), "no call was running to interrupt");
  }
}
