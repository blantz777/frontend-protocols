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
package net.blantz.protocol.gemini;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("GeminiAdapter")
class GeminiAdapterTest {

  private GeminiAdapter adapter;

  @BeforeEach
  void setUp() {
    adapter = new GeminiAdapter();
  }

  @Test
  @DisplayName("toPrompt joins all parts from all contents with newline")
  void toPromptJoinsParts() {
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user",
                    List.of(
                        new GeminiRequest.GeminiContent.Part("hello"),
                        new GeminiRequest.GeminiContent.Part("world")))),
            null,
            null);
    assertEquals("hello\nworld", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt uses only the last user turn (skips history)")
  void toPromptMultipleContents() {
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("earlier turn"))),
                new GeminiRequest.GeminiContent(
                    "model", List.of(new GeminiRequest.GeminiContent.Part("model reply"))),
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("current message")))),
            null,
            null);
    assertEquals("current message", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt returns single part without newline")
  void toPromptSinglePart() {
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("only part")))),
            null,
            null);
    assertEquals("only part", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt with generationConfig object (exercises GenerationConfig constructor)")
  void toPromptWithGenerationConfig() {
    GeminiRequest.GenerationConfig config = new GeminiRequest.GenerationConfig(0.7, 512);
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
            config,
            null);
    assertAll(
        () -> assertEquals("hello", adapter.toPrompt(req)),
        () -> assertEquals(0.7, config.temperature()),
        () -> assertEquals(512, config.maxOutputTokens()));
  }

  @Test
  @DisplayName("toPrompt strips <session_context> blocks injected by Gemini CLI")
  void toPromptStripsSessionContext() {
    String raw = "<session_context>\nfile tree...\n</session_context>\nhello";
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part(raw)))),
            null,
            null);
    assertEquals("hello", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt prepends systemInstruction text before contents")
  void toPromptWithSystemInstruction() {
    GeminiRequest.GeminiContent sysInstr =
        new GeminiRequest.GeminiContent(
            "user", List.of(new GeminiRequest.GeminiContent.Part("You are a helpful assistant.")));
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
            null,
            sysInstr);
    assertEquals("You are a helpful assistant.\nhello", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt handles null systemInstruction gracefully")
  void toPromptNullSystemInstruction() {
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
            null,
            null);
    assertEquals("hello", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt(req, false) skips the system instruction entirely")
  void toPromptExcludesSystemInstruction() {
    GeminiRequest.GeminiContent sysInstr =
        new GeminiRequest.GeminiContent(
            "user", List.of(new GeminiRequest.GeminiContent.Part("SYSTEM PROMPT")));
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
            null,
            sysInstr);
    // includeSystemInstruction=false → the system instruction text must NOT appear.
    assertEquals("hello", adapter.toPrompt(req, false));
  }

  @Test
  @DisplayName("toPrompt handles systemInstruction with null parts list")
  void toPromptSystemInstructionNullParts() {
    GeminiRequest.GeminiContent sysInstr = new GeminiRequest.GeminiContent("user", null);
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
            null,
            sysInstr);
    // systemInstruction().parts() == null → the system-instruction branch is skipped.
    assertEquals("hello", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt filters null/blank parts from the system instruction")
  void toPromptFiltersBlankSystemInstructionParts() {
    GeminiRequest.GeminiContent sysInstr =
        new GeminiRequest.GeminiContent(
            "user",
            java.util.Arrays.asList(
                new GeminiRequest.GeminiContent.Part(null),
                new GeminiRequest.GeminiContent.Part("   "),
                new GeminiRequest.GeminiContent.Part("real system text")));
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
            null,
            sysInstr);
    // Only the non-blank, non-null system part survives the filter.
    assertEquals("real system text\nhello", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt filters null/blank parts from the last user turn")
  void toPromptFiltersBlankUserParts() {
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user",
                    java.util.Arrays.asList(
                        new GeminiRequest.GeminiContent.Part(null),
                        new GeminiRequest.GeminiContent.Part("  "),
                        new GeminiRequest.GeminiContent.Part("kept")))),
            null,
            null);
    assertEquals("kept", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toPrompt drops a user part that becomes blank after session_context stripping")
  void toPromptDropsPartBlankAfterStripping() {
    // The whole part is a <session_context> block; after stripping it is blank and must be
    // dropped by the post-strip !isBlank() filter, leaving an empty prompt.
    String onlyContext = "<session_context>\nworkspace metadata\n</session_context>";
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user", List.of(new GeminiRequest.GeminiContent.Part(onlyContext)))),
            null,
            null);
    assertEquals("", adapter.toPrompt(req));
  }

  @Test
  @DisplayName("toResponse wraps text in a GeminiResponse with STOP reason")
  void toResponseWrapsText() {
    GeminiResponse response = adapter.toResponse("my reply");
    assertAll(
        () -> assertEquals(1, response.candidates().size()),
        () -> assertEquals("STOP", response.candidates().get(0).finishReason()),
        () -> assertEquals("model", response.candidates().get(0).content().role()),
        () -> assertEquals(1, response.candidates().get(0).content().parts().size()),
        () ->
            assertEquals("my reply", response.candidates().get(0).content().parts().get(0).text()));
  }

  @Test
  @DisplayName(
      "toPrompt: the last user turn even when a model turn follows; blank and null parts drop")
  void toPromptSkipsModelAndBlanks() {
    GeminiRequest req =
        new GeminiRequest(
            List.of(
                new GeminiRequest.GeminiContent(
                    "user",
                    java.util.Arrays.asList(
                        new GeminiRequest.GeminiContent.Part("hello"),
                        new GeminiRequest.GeminiContent.Part(null),
                        new GeminiRequest.GeminiContent.Part("  "),
                        new GeminiRequest.GeminiContent.Part(
                            "<session_context>cwd</session_context>\n"))),
                new GeminiRequest.GeminiContent(
                    "model", List.of(new GeminiRequest.GeminiContent.Part("model reply")))),
            null,
            null);
    assertEquals("hello", adapter.toPrompt(req));
  }
}
