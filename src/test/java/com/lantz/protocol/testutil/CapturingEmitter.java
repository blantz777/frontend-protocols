package com.lantz.protocol.testutil;

import java.io.IOException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * An {@link SseEmitter} that records the SSE text it is asked to send, or fails every send after
 * {@link #failAfter} events (a client that went away).
 */
public final class CapturingEmitter extends SseEmitter {

  private final StringBuilder sent = new StringBuilder();
  private int failAfter = Integer.MAX_VALUE;
  private int sends;
  private RuntimeException failure;

  /** Creates the emitter. */
  public CapturingEmitter() {
    super(1_000L);
  }

  /** Makes every send after the first {@code events} throw an {@link IOException}. */
  public CapturingEmitter failAfter(final int events) {
    this.failAfter = events;
    return this;
  }

  /** Makes every send throw {@code e} instead (e.g. an emitter that already completed). */
  public CapturingEmitter failWith(final RuntimeException e) {
    this.failure = e;
    return this;
  }

  @Override
  public void send(final SseEventBuilder builder) throws IOException {
    if (failure != null) throw failure;
    if (sends++ >= failAfter) throw new IOException("client gone");
    for (final ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
      sent.append(part.getData());
    }
  }

  /** The SSE text sent so far. */
  public String sent() {
    return sent.toString();
  }
}
