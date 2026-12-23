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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ClientDisconnectedException;
import org.jspecify.annotations.Nullable;

/**
 * Starts a backend call before the response is chosen, so a call that fails at once (a prompt
 * longer than the model's window, refused before any token) can still get a plain HTTP error
 * instead of an error inside a stream that has already said 200.
 *
 * <p>{@link #start} runs the call on its own thread, holding its events. {@link #earlyFailure}
 * waits a short while: the call's failure if it failed in that time, else {@code null}. Then {@link
 * #attached} is the {@link BackendCall} a stream writer runs: it sends the held events to the
 * writer, forwards the rest as they come, and returns (or throws) when the call does. A writer
 * whose client is gone stops the call at its next event; one interrupted while it waits (its
 * keepalive found the client gone, {@link EventWriter#keepAlive}) interrupts the call's thread too,
 * so a call still waiting in a node's queue leaves it (Ai-router#19).
 */
public final class EarlyStart implements ChatSink {

  private final ReentrantLock lock = new ReentrantLock();
  private final Condition changed = lock.newCondition();
  private final List<ChatEvent> held = new ArrayList<>();
  private @Nullable ChatSink target;
  private boolean finished;
  private boolean cancelled;
  private @Nullable RuntimeException failure;
  private @Nullable Thread runnerThread;

  private EarlyStart() {}

  /**
   * Starts the call.
   *
   * @param call the backend call
   * @param executor runs it
   * @return the started call
   */
  public static EarlyStart start(final BackendCall call, final Executor executor) {
    final EarlyStart early = new EarlyStart();
    executor.execute(early.runner(call));
    return early;
  }

  private Runnable runner(final BackendCall call) {
    return () -> {
      lock.lock();
      try {
        if (cancelled) return;
        runnerThread = Thread.currentThread();
      } finally {
        lock.unlock();
      }
      RuntimeException error = null;
      try {
        call.call(this);
      } catch (RuntimeException e) {
        error = e;
      }
      lock.lock();
      try {
        failure = error;
        finished = true;
        changed.signalAll();
      } finally {
        lock.unlock();
        Thread.interrupted(); // a cancel's interrupt ends here, with the call
      }
    };
  }

  /**
   * Waits up to {@code waitMs} for the call to send an event or end.
   *
   * @param waitMs the longest wait
   * @return the call's failure when it failed before sending anything, else {@code null}
   */
  public @Nullable RuntimeException earlyFailure(final long waitMs) {
    long nanos = TimeUnit.MILLISECONDS.toNanos(waitMs);
    lock.lock();
    try {
      while (!finished && held.isEmpty() && nanos > 0) {
        nanos = changed.awaitNanos(nanos);
      }
      return held.isEmpty() ? failure : null; // failure is set only once finished
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    } finally {
      lock.unlock();
    }
  }

  /**
   * The call as a writer runs it: held events first, then the rest as they come.
   *
   * @return the backend call to hand the writer
   */
  public BackendCall attached() {
    return this::attach;
  }

  private void attach(final ChatSink sink) {
    lock.lock();
    try {
      try {
        for (final ChatEvent event : held) sink.accept(event);
      } catch (ClientDisconnectedException e) {
        cancelled = true;
        throw e;
      }
      held.clear();
      target = sink;
      while (!finished) {
        try {
          changed.await();
        } catch (InterruptedException e) {
          // The writer found the client gone: stop the call wherever it is.
          cancelled = true;
          if (runnerThread != null) runnerThread.interrupt();
          throw new ClientDisconnectedException(e);
        }
      }
      if (failure != null) throw failure;
    } finally {
      lock.unlock();
    }
  }

  @Override
  public void accept(final ChatEvent event) {
    lock.lock();
    try {
      if (cancelled) throw new ClientDisconnectedException(null);
      if (target == null) {
        held.add(event);
        changed.signalAll();
        return;
      }
      try {
        target.accept(event);
      } catch (ClientDisconnectedException e) {
        cancelled = true;
        throw e;
      }
    } finally {
      lock.unlock();
    }
  }
}
