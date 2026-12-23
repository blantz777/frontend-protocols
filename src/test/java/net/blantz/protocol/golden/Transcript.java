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
package net.blantz.protocol.golden;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;

/**
 * Golden wire transcripts: drives a request through MockMvc (completing async SSE/NDJSON
 * responses), renders status, the headers clients care about and the exact body, normalizes the
 * values that change per run (ids, timestamps) and compares with {@code
 * src/test/resources/golden/<name>.txt}.
 *
 * <p>A missing golden file is recorded from the current output and the test fails, so a new
 * transcript is always looked at once before it guards anything. To re-record one, delete it.
 */
final class Transcript {

  private static final List<String> HEADERS =
      List.of("Content-Type", "Cache-Control", "X-Accel-Buffering");

  private Transcript() {}

  /** Performs the request and returns its normalized transcript. */
  static String of(final MockMvc mvc, final RequestBuilder request) {
    try {
      MvcResult result = mvc.perform(request).andReturn();
      if (result.getRequest().isAsyncStarted()) {
        result.getAsyncResult(10_000);
        result = mvc.perform(asyncDispatch(result)).andReturn();
      }
      return render(result.getResponse());
    } catch (Exception e) {
      Throwable cause = e;
      while (cause.getCause() != null && !(cause instanceof RuntimeException)) {
        cause = cause.getCause();
      }
      return "EXCEPTION " + cause.getClass().getName() + ": " + cause.getMessage() + "\n";
    }
  }

  /** Renders an already-completed response (for requests performed concurrently). */
  static String render(final MockHttpServletResponse response) throws IOException {
    return normalize(renderRaw(response));
  }

  /** Renders a completed response without normalizing generated ids and timestamps. */
  static String renderRaw(final MockHttpServletResponse response) throws IOException {
    final StringBuilder sb = new StringBuilder();
    sb.append("HTTP ").append(response.getStatus()).append('\n');
    for (final String header : HEADERS) {
      final String value = response.getHeader(header);
      if (value != null) sb.append(header).append(": ").append(value).append('\n');
    }
    sb.append('\n').append(response.getContentAsString(StandardCharsets.UTF_8));
    return sb.toString();
  }

  /** Replaces per-run values (generated ids, timestamps) with stable placeholders. */
  static String normalize(final String body) {
    return body.replaceAll("chatcmpl-[0-9a-f]+", "chatcmpl-<id>")
        .replaceAll("\"cmpl-[0-9a-f]{24}", "\"cmpl-<id>")
        .replaceAll("msg_[0-9a-f]{24}", "msg_<id>")
        .replaceAll("toolu_[0-9a-f]{24}", "toolu_<id>")
        .replaceAll("\"created\":[1-9][0-9]*", "\"created\":<ts>")
        .replaceAll("\"(created_at|modified_at)\":\"[^\"]+\"", "\"$1\":\"<ts>\"");
  }

  /** Asserts the request's transcript matches the golden file {@code name}. */
  static void assertGolden(final String name, final MockMvc mvc, final RequestBuilder request) {
    assertGolden(name, of(mvc, request));
  }

  /** Asserts a transcript matches the golden file {@code name}, recording it when missing. */
  static void assertGolden(final String name, final String actual) {
    final String resource = "/golden/" + name + ".txt";
    try (InputStream in = Transcript.class.getResourceAsStream(resource)) {
      if (in == null) {
        final Path file = Path.of("src/test/resources/golden", name + ".txt");
        Files.createDirectories(file.getParent());
        Files.writeString(file, actual, StandardCharsets.UTF_8);
        fail("Recorded missing golden transcript " + file + " — review it and rerun");
      }
      assertEquals(new String(in.readAllBytes(), StandardCharsets.UTF_8), actual, name);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
