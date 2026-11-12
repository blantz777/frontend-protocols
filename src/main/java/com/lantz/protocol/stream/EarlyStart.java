package com.lantz.protocol.stream;

import com.lantz.protocol.backend.ChatEvent;
import com.lantz.protocol.backend.ChatSink;
import com.lantz.protocol.backend.ClientDisconnectedException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Starts a backend call before the response is chosen, so a call that fails at once (a prompt
 * longer than the model's window, refused before any token) can still get a plain HTTP error
 * instead of an error inside a stream that has already said 200.
 *
 * <p>{@link #start} runs the call on its own thread, holding its events. {@link #earlyFailure}
 * waits a short while: the call's failure if it failed in that time, else {@code null}. Then {@link
 * #attached} is the {@link BackendCall} a stream writer runs: it sends the held events to the
 * writer, forwards the rest as they come, and returns (or throws) when the call does. A writer
 * whose client is gone stops the call at its next event.
 */
public final class EarlyStart implements ChatSink {

  private final ReentrantLock lock = new ReentrantLock();
  private final Condition changed = lock.newCondition();
  private final List<ChatEvent> held = new ArrayList<>();
  private ChatSink target;
  private boolean finished;
  private boolean cancelled;
  private RuntimeException failure;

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
      }
    };
  }

  /**
   * Waits up to {@code waitMs} for the call to send an event or end.
   *
   * @param waitMs the longest wait
   * @return the call's failure when it failed before sending anything, else {@code null}
   */
  public RuntimeException earlyFailure(final long waitMs) {
    long nanos = TimeUnit.MILLISECONDS.toNanos(waitMs);
    lock.lock();
    try {
      while (!finished && held.isEmpty() && nanos > 0) {
        nanos = changed.awaitNanos(nanos);
      }
      return finished && held.isEmpty() ? failure : null;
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
      while (!finished) changed.awaitUninterruptibly();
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
