package com.lantz.protocol.stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.lantz.protocol.backend.ChatBackend;
import com.lantz.protocol.backend.ChatEvent;
import com.lantz.protocol.backend.ChatRequest;
import com.lantz.protocol.backend.ChatSink;
import com.lantz.protocol.backend.ClientDisconnectedException;
import com.lantz.protocol.backend.ModelInfo;
import com.lantz.protocol.backend.Protocol;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("EventWriter")
class EventWriterTest {

  /** Records what the base class asks it to write; can fail a given write. */
  private static final class Recorder extends EventWriter {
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
    protected void writeToolCalls(final List<com.lantz.protocol.backend.ToolCall> calls)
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
}
