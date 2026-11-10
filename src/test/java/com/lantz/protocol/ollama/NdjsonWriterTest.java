package com.lantz.protocol.ollama;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.lantz.protocol.backend.ChatEvent;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("NdjsonWriter")
class NdjsonWriterTest {

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();

  @Test
  @DisplayName("progress is shown as answer text; an empty progress message is skipped")
  void progress() {
    final NdjsonWriter writer = new NdjsonWriter(out, new ObjectMapper(), "m", false);
    writer.accept(new ChatEvent.Progress(""));
    writer.accept(new ChatEvent.Progress(null));
    writer.accept(new ChatEvent.Progress("Reviewing"));
    assertAll(
        () -> assertEquals(1, out.toString().split("\n").length),
        () -> assertTrue(out.toString().contains("\"content\":\"Reviewing\"")));
  }

  @Test
  @DisplayName("a client tool call cannot be carried: it becomes the error line")
  void toolUse() {
    new NdjsonWriter(out, new ObjectMapper(), "m", true)
        .accept(new ChatEvent.ToolUse("t", JsonNodeFactory.instance.objectNode()));
    assertEquals("{\"error\":\"Tool 't' cannot be run by this client\"}\n", out.toString());
  }
}
