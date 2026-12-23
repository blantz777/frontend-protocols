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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ClientDisconnectedException;
import net.blantz.protocol.backend.PromptTooLongException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("EarlyStart")
class EarlyStartTest {

  private final Executor executor = Executors.newVirtualThreadPerTaskExecutor();
  private final List<ChatEvent> received = new CopyOnWriteArrayList<>();
  private final ChatSink recorder = received::add;

  @Test
  @DisplayName("a call that fails at once reports its failure")
  void failsAtOnce() {
    final PromptTooLongException tooLong = new PromptTooLongException(40_000, 32_768);
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              throw tooLong;
            },
            executor);
    assertAll(
        () -> assertSame(tooLong, call.earlyFailure(5_000)),
        () ->
            assertEquals("prompt is too long: 40000 tokens > 32768 maximum", tooLong.getMessage()),
        () -> assertEquals(40_000, tooLong.promptTokens()),
        () -> assertEquals(32_768, tooLong.maxTokens()));
  }

  @Test
  @DisplayName("a slow call is not a failure; its events arrive once attached")
  void slowCall() throws Exception {
    final CountDownLatch go = new CountDownLatch(1);
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              await(go);
              sink.text("late");
              sink.accept(new ChatEvent.Done(3, 1_234));
            },
            executor);
    assertNull(call.earlyFailure(20));
    go.countDown();
    call.attached().call(recorder);
    assertEquals(
        List.of(new ChatEvent.Text("late"), new ChatEvent.Done(3, 1_234)), List.copyOf(received));
  }

  @Test
  @DisplayName("events sent before attaching are held, then sent in order")
  void heldEvents() {
    final CountDownLatch go = new CountDownLatch(1);
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              sink.text("a");
              await(go);
              sink.text("b");
            },
            executor);
    assertNull(call.earlyFailure(5_000), "an event came first: not an early failure");
    go.countDown();
    call.attached().call(recorder);
    assertEquals(List.of(new ChatEvent.Text("a"), new ChatEvent.Text("b")), List.copyOf(received));
  }

  @Test
  @DisplayName("a failure after an event is thrown to the writer, not reported early")
  void laterFailure() {
    final IllegalStateException boom = new IllegalStateException("boom");
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              sink.text("a");
              throw boom;
            },
            executor);
    assertNull(call.earlyFailure(5_000));
    final IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> call.attached().call(recorder));
    assertSame(boom, thrown);
  }

  @Test
  @DisplayName("a call that ends cleanly with nothing is not a failure")
  void emptyCall() {
    final EarlyStart call = EarlyStart.start(sink -> {}, executor);
    assertNull(call.earlyFailure(5_000));
    call.attached().call(recorder);
    assertTrue(received.isEmpty());
  }

  @Test
  @DisplayName("a gone client stops the call: held events")
  void goneWhileFlushing() throws Exception {
    final CountDownLatch go = new CountDownLatch(1);
    final AtomicReference<RuntimeException> seen = new AtomicReference<>();
    final CountDownLatch ended = new CountDownLatch(1);
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              sink.text("a");
              await(go);
              try {
                sink.text("b");
              } catch (RuntimeException e) {
                seen.set(e);
              } finally {
                ended.countDown();
              }
            },
            executor);
    call.earlyFailure(5_000);
    final ChatSink gone =
        event -> {
          throw new ClientDisconnectedException(null);
        };
    assertThrows(ClientDisconnectedException.class, () -> call.attached().call(gone));
    go.countDown();
    assertTrue(ended.await(5, TimeUnit.SECONDS));
    assertTrue(seen.get() instanceof ClientDisconnectedException);
  }

  @Test
  @DisplayName("a gone client stops the call: forwarded events")
  void goneWhileForwarding() {
    final AtomicInteger sent = new AtomicInteger();
    // The producer waits until the client has seen its first event: unchecked, it could buffer all
    // 1,000 before the client attaches (a busy machine), and nothing would be left to stop.
    final CountDownLatch seen = new CountDownLatch(1);
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              sink.text("x");
              sent.incrementAndGet();
              await(seen);
              for (int i = 1; i < 1_000; i++) {
                sink.text("x");
                sent.incrementAndGet();
              }
            },
            executor);
    final ChatSink gone =
        event -> {
          seen.countDown();
          throw new ClientDisconnectedException(null);
        };
    assertThrows(ClientDisconnectedException.class, () -> call.attached().call(gone));
    assertTrue(sent.get() < 1_000);
  }

  @Test
  @DisplayName("an interrupted wait gives no early failure")
  void interrupted() {
    final CountDownLatch go = new CountDownLatch(1);
    final EarlyStart call = EarlyStart.start(sink -> await(go), executor);
    Thread.currentThread().interrupt();
    try {
      assertNull(call.earlyFailure(5_000));
      assertTrue(Thread.interrupted());
    } finally {
      go.countDown();
    }
  }

  @Test
  @DisplayName("a writer interrupted while it waits (client gone) interrupts the call's thread")
  void writerInterruptedCancelsTheCall() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch callInterrupted = new CountDownLatch(1);
    final EarlyStart call =
        EarlyStart.start(
            sink -> {
              started.countDown();
              try {
                Thread.sleep(30_000); // waiting in a node's queue
              } catch (InterruptedException e) {
                callInterrupted.countDown();
                throw new IllegalStateException("cancelled", e);
              }
            },
            executor);
    assertTrue(started.await(5, TimeUnit.SECONDS));
    final java.util.concurrent.atomic.AtomicReference<Throwable> thrown =
        new java.util.concurrent.atomic.AtomicReference<>();
    final Thread writer =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    call.attached().call(recorder);
                  } catch (RuntimeException e) {
                    thrown.set(e);
                  }
                });
    Thread.sleep(100);
    writer.interrupt();
    writer.join(5_000);

    assertTrue(callInterrupted.await(5, TimeUnit.SECONDS), "the call's thread was interrupted");
    assertTrue(thrown.get() instanceof ClientDisconnectedException);
    assertThrows(ClientDisconnectedException.class, () -> call.accept(new ChatEvent.Text("x")));
  }

  @Test
  @DisplayName("a call cancelled before its thread starts never runs")
  void cancelledBeforeStart() throws Exception {
    final java.util.concurrent.atomic.AtomicBoolean ran =
        new java.util.concurrent.atomic.AtomicBoolean();
    final java.util.List<Runnable> queued = new java.util.ArrayList<>();
    final EarlyStart call = EarlyStart.start(sink -> ran.set(true), queued::add);
    final Thread writer =
        Thread.ofVirtual()
            .unstarted(
                () -> {
                  try {
                    call.attached().call(recorder);
                  } catch (ClientDisconnectedException e) {
                    // expected
                  }
                });
    writer.start();
    Thread.sleep(50);
    writer.interrupt();
    writer.join(5_000);
    queued.forEach(Runnable::run);
    assertFalse(ran.get());
  }

  @Test
  @DisplayName("Streams.start runs the call on the stream executor")
  void streamsStart() {
    final EarlyStart call = Streams.start(sink -> sink.text("hi"));
    assertNull(call.earlyFailure(5_000));
    call.attached().call(recorder);
    assertEquals(List.of(new ChatEvent.Text("hi")), List.copyOf(received));
  }

  private static void await(final CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  @DisplayName("held events are handed over once: attaching again replays nothing")
  void heldOnce() {
    final EarlyStart call = EarlyStart.start(sink -> sink.text("a"), executor);
    assertNull(call.earlyFailure(5_000));
    call.attached().call(recorder);
    call.attached().call(recorder);
    assertEquals(List.of(new ChatEvent.Text("a")), List.copyOf(received));
  }

  @Test
  @DisplayName("a writer interrupted before the call's thread starts gets a disconnect")
  void interruptedBeforeStart() throws Exception {
    final java.util.List<Runnable> queued = new java.util.ArrayList<>();
    final EarlyStart call = EarlyStart.start(sink -> sink.text("x"), queued::add);
    final java.util.concurrent.atomic.AtomicReference<Throwable> thrown =
        new java.util.concurrent.atomic.AtomicReference<>();
    final Thread writer =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    call.attached().call(recorder);
                  } catch (RuntimeException e) {
                    thrown.set(e);
                  }
                });
    Thread.sleep(50);
    writer.interrupt();
    writer.join(5_000);
    assertTrue(thrown.get() instanceof ClientDisconnectedException, String.valueOf(thrown.get()));
  }
}
