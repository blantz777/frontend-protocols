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
package net.blantz.protocol.anthropic;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Streamed Claude Code turns: the model shown, and the tool_use ids of parallel duplicates. */
@DisplayName("AnthropicService streaming")
class AnthropicStreamTest {

  private static final Pattern TOOL_ID = Pattern.compile("toolu_[0-9a-f]{24}");

  /** Answers every turn by calling the tool named by the prompt. */
  private final ChatBackend backend =
      new ChatBackend() {
        @Override
        public void chat(final ChatRequest request, final ChatSink sink) {
          sink.accept(new ChatEvent.ToolUse(request.prompt(), null));
        }

        @Override
        public List<ModelInfo> models() {
          return List.of();
        }

        @Override
        public String defaultModel() {
          return "default-model";
        }
      };

  private final AnthropicService service =
      new AnthropicService(
          backend, new FormatAdapter("srv"), new SessionIdExtractor(), new AnthropicUtils(), 5_000);
  private final AtomicLong now = new AtomicLong(1_000_000);
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    service.useClock(now::get);
    mvc = MockMvcBuilders.standaloneSetup(new AnthropicController(service)).build();
  }

  private String sse(final String model, final String tool) throws Exception {
    final String body =
        "{"
            + model
            + "\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\""
            + tool
            + "\"}]}";
    final MvcResult started =
        mvc.perform(
                post("/v1/messages")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Claude-Code-Session-Id", "11111111-2222-3333-4444-555555555555")
                    .content(body))
            .andReturn();
    started.getAsyncResult(10_000);
    return mvc.perform(asyncDispatch(started))
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private String toolId(final String tool) throws Exception {
    final Matcher m = TOOL_ID.matcher(sse("", tool));
    assertTrue(m.find(), "a tool_use id");
    return m.group();
  }

  @Test
  @DisplayName("without a model the backend's default is shown; an empty tool input is {}")
  void defaultModel() throws Exception {
    final String missing = sse("", "a");
    final String blank = sse("\"model\":\" \",", "a");
    assertAll(
        () -> assertTrue(missing.contains("\"model\":\"default-model\""), missing),
        () -> assertTrue(blank.contains("\"model\":\"default-model\""), blank),
        () -> assertTrue(missing.contains("\"partial_json\":\"{}\""), missing));
  }

  @Test
  @DisplayName("a tool's id is replayed inside the window only")
  void idWindow() throws Exception {
    final String first = toolId("a");
    now.addAndGet(AnthropicService.DEDUP_WINDOW_MS - 1);
    final String inside = toolId("a");
    now.addAndGet(1);
    final String after = toolId("a");
    assertAll(() -> assertEquals(first, inside), () -> assertNotEquals(first, after));
  }

  @Test
  @DisplayName("another tool's call doesn't drop a live id")
  void otherToolsKeepIds() throws Exception {
    final String first = toolId("a");
    now.addAndGet(1);
    toolId("b");
    now.addAndGet(1);
    assertEquals(first, toolId("a"));
  }
}
