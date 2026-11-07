package com.lantz.protocol.utils;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.lantz.mcpserver.config.McpToolProvider;
import com.lantz.mcpserver.pojo.ToolDefinition;
import com.lantz.mcpserver.pojo.ToolParameter;
import com.lantz.protocol.interfaces.LocalConfig;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("ProtocolUtils")
class ProtocolUtilsTest {

  @Mock private LocalConfig localConfig;

  @Mock private McpToolProvider mcpToolProvider;

  private ProtocolUtils protocolUtils;
  private final ObjectMapper mapper = new ObjectMapper();

  private static WireMockServer wireMock;

  @BeforeAll
  static void startWireMock() {
    wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    wireMock.start();
    configureFor("localhost", wireMock.port());
  }

  @AfterAll
  static void stopWireMock() {
    wireMock.stop();
  }

  @BeforeEach
  void setUp() {
    protocolUtils = new ProtocolUtils(localConfig);
    wireMock.resetAll();
  }

  // ── buildToolArguments ────────────────────────────────────────────────────

  @Nested
  @DisplayName("buildToolArguments")
  class BuildToolArguments {

    @Test
    @DisplayName("generate_image uses full prompt as 'prompt' arg")
    void generateImage() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "generate_image", "a sunset over the ocean");
      assertEquals("a sunset over the ocean", args.path("prompt").asText());
    }

    @Test
    @DisplayName("generate_image: edit marker is parsed into edit_image_url + stripped prompt")
    void generateImageEditMarker() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper,
              mcpToolProvider,
              "generate_image",
              "[[EDIT_IMAGE_URL:http://host/images/a.png]] make the sky darker");
      assertAll(
          () -> assertEquals("http://host/images/a.png", args.path("edit_image_url").asText()),
          () -> assertEquals("make the sky darker", args.path("prompt").asText()),
          () -> assertTrue(args.path("reference_image_url").isMissingNode()));
    }

    @Test
    @DisplayName(
        "generate_image: a bare URL in the prompt becomes reference_image_url and is stripped")
    void generateImageReferenceUrl() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper,
              mcpToolProvider,
              "generate_image",
              "using this link http://example.com/cat.png make something similar but with a hat");
      assertAll(
          () ->
              assertEquals("http://example.com/cat.png", args.path("reference_image_url").asText()),
          () ->
              assertEquals(
                  "using this link make something similar but with a hat",
                  args.path("prompt").asText()),
          () -> assertTrue(args.path("edit_image_url").isMissingNode()));
    }

    @Test
    @DisplayName("generate_image: trailing sentence punctuation is not treated as part of the URL")
    void generateImageReferenceUrlTrimsTrailingPunctuation() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper,
              mcpToolProvider,
              "generate_image",
              "reference: http://example.com/cat.png. Make it bigger.");
      assertEquals("http://example.com/cat.png", args.path("reference_image_url").asText());
    }

    @Test
    @DisplayName("generate_image: only the first URL is extracted when the prompt contains several")
    void generateImageReferenceUrlOnlyFirst() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper,
              mcpToolProvider,
              "generate_image",
              "like http://example.com/a.png not http://example.com/b.png");
      assertEquals("http://example.com/a.png", args.path("reference_image_url").asText());
    }

    @Test
    @DisplayName(
        "generate_image: falls back to the whole prompt if stripping the URL leaves nothing")
    void generateImageReferenceUrlOnlyContent() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "generate_image", "http://example.com/cat.png");
      assertEquals("http://example.com/cat.png", args.path("prompt").asText());
    }

    @Test
    @DisplayName("deep_code_review extracts code block from fenced markdown")
    void deepCodeReviewFenced() {
      String prompt = "Review this:\n```java\nint x = 1;\n```";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "deep_code_review", prompt);
      assertEquals("int x = 1;", args.path("code").asText());
    }

    @Test
    @DisplayName("deep_code_review uses full prompt when no code block present")
    void deepCodeReviewNoFence() {
      String prompt = "int x = 1;";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "deep_code_review", prompt);
      assertEquals("int x = 1;", args.path("code").asText());
    }

    @Test
    @DisplayName("review_directory extracts file path from prompt")
    void reviewDirectory() {
      String prompt = "review directory /home/user/projects/myapp";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "review_directory", prompt);
      assertEquals("/home/user/projects/myapp", args.path("path").asText());
    }

    @Test
    @DisplayName("review_file extracts file path from prompt")
    void reviewFile() {
      String prompt = "review file /home/user/projects/myapp/Foo.java";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "review_file", prompt);
      assertEquals("/home/user/projects/myapp/Foo.java", args.path("path").asText());
    }

    @Test
    @DisplayName("review_directory returns empty string when no path found")
    void reviewDirectoryNoPath() {
      String prompt = "review the code";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "review_directory", prompt);
      assertEquals("", args.path("path").asText());
    }

    @Test
    @DisplayName("review_directory strips injected XML tags before extracting path")
    void reviewDirectoryStripsInjectedTags() {
      String prompt =
          "<local-command-caveat>Caveat text here.</local-command-caveat>\n\n"
              + "Please review directory: /Users/brian/git/Ai-router/src";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "review_directory", prompt);
      assertEquals("/Users/brian/git/Ai-router/src", args.path("path").asText());
    }

    @Test
    @DisplayName("generate_with_plan uses full prompt as 'description' arg")
    void generateWithPlan() {
      String prompt = "build me a REST API";
      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "generate_with_plan", prompt);
      assertEquals("build me a REST API", args.path("description").asText());
    }

    @Test
    @DisplayName("unknown tool with known parameter uses first param name")
    void unknownToolWithParam() {
      ToolDefinition td =
          ToolDefinition.of(
              "custom_tool",
              "desc",
              List.of(new ToolParameter("query", "The query")),
              p -> false,
              (args, key) -> mapper.createArrayNode());
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(td));

      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "custom_tool", "my query text");
      assertEquals("my query text", args.path("query").asText());
    }

    @Test
    @DisplayName("unknown tool with location parameter extracts location from prompt")
    void unknownToolWithLocationParam() {
      ToolDefinition td =
          ToolDefinition.of(
              "get_weather",
              "desc",
              List.of(new ToolParameter("location", "City name")),
              p -> false,
              (args, key) -> mapper.createArrayNode());
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(td));

      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "get_weather", "what is the weather in Tampa");
      // Should extract location from prompt
      assertNotNull(args.path("location").asText());
    }

    @Test
    @DisplayName("unknown tool not in registry falls back to 'input' param name")
    void unknownToolNotInRegistry() {
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of());

      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "mystery_tool", "some text");
      assertEquals("some text", args.path("input").asText());
    }

    @Test
    @DisplayName("unknown tool with extra required params throws MissingToolArgumentsException")
    void unknownToolWithExtraRequiredParamsThrows() {
      ToolDefinition td =
          ToolDefinition.of(
              "add_comment_to_pending_review",
              "desc",
              List.of(
                  new ToolParameter("body", "Comment body"),
                  new ToolParameter("owner", "Repo owner"),
                  new ToolParameter("repo", "Repo name")),
              p -> false,
              (args, key) -> mapper.createArrayNode());
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(td));

      MissingToolArgumentsException ex =
          assertThrows(
              MissingToolArgumentsException.class,
              () ->
                  protocolUtils.buildToolArguments(
                      mapper, mcpToolProvider, "add_comment_to_pending_review", "some body text"));
      assertEquals("add_comment_to_pending_review", ex.toolName());
      assertEquals(List.of("owner", "repo"), ex.missingParameters());
    }

    @Test
    @DisplayName("unknown tool with extra optional params does not throw")
    void unknownToolWithExtraOptionalParamsDoesNotThrow() {
      ToolDefinition td =
          ToolDefinition.of(
              "search_things",
              "desc",
              List.of(
                  new ToolParameter("query", "Search text"),
                  new ToolParameter("limit", "Max results", true)),
              p -> false,
              (args, key) -> mapper.createArrayNode());
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(td));

      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "search_things", "widgets");
      assertEquals("widgets", args.path("query").asText());
    }
  }

  // ── extractTextFromToolResult ─────────────────────────────────────────────

  @Nested
  @DisplayName("extractTextFromToolResult")
  class ExtractTextFromToolResult {

    @Test
    @DisplayName("extracts text from single text item")
    void singleTextItem() {
      ArrayNode result = mapper.createArrayNode();
      result.addObject().put("type", "text").put("text", "hello world");
      assertEquals("hello world", protocolUtils.extractTextFromToolResult(result));
    }

    @Test
    @DisplayName("concatenates multiple text items")
    void multipleTextItems() {
      ArrayNode result = mapper.createArrayNode();
      result.addObject().put("type", "text").put("text", "part1 ");
      result.addObject().put("type", "text").put("text", "part2");
      assertEquals("part1 part2", protocolUtils.extractTextFromToolResult(result));
    }

    @Test
    @DisplayName("skips non-text items")
    void skipsNonTextItems() {
      ArrayNode result = mapper.createArrayNode();
      result.addObject().put("type", "image").put("data", "base64...");
      result.addObject().put("type", "text").put("text", "only this");
      assertEquals("only this", protocolUtils.extractTextFromToolResult(result));
    }

    @Test
    @DisplayName("returns empty string for empty array")
    void emptyArray() {
      ArrayNode result = mapper.createArrayNode();
      assertEquals("", protocolUtils.extractTextFromToolResult(result));
    }
  }

  // ── extractLocation (via buildToolArguments for unknown location tool) ─────

  @Nested
  @DisplayName("extractLocation via buildToolArguments")
  class ExtractLocation {

    private ToolDefinition weatherTool() {
      return ToolDefinition.of(
          "get_weather_forecast",
          "Get weather",
          List.of(new ToolParameter("location", "City name")),
          p -> false,
          (args, key) -> mapper.createArrayNode());
    }

    @Test
    @DisplayName("extracts location via 'in <place>' pattern")
    void inPattern() {
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(weatherTool()));
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper,
              mcpToolProvider,
              "get_weather_forecast",
              "What is the weather in New York today?");
      assertEquals("New York", args.get("location").asText());
    }

    @Test
    @DisplayName("extracts location via 'for <place>' pattern")
    void forPattern() {
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(weatherTool()));
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "get_weather_forecast", "forecast for Boston tomorrow");
      assertEquals("Boston", args.get("location").asText());
    }

    @Test
    @DisplayName("strips leading weather word when no in/for pattern")
    void stripsWeatherWord() {
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(weatherTool()));
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "get_weather_forecast", "weather London");
      assertEquals("London", args.get("location").asText());
    }

    @Test
    @DisplayName("uses last line when prompt is multiline (prior context prepended)")
    void multilineUsesLastLine() {
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(weatherTool()));
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper,
              mcpToolProvider,
              "get_weather_forecast",
              "what is the weather in Miami?\nwhat about in Seattle?");
      assertEquals("Seattle", args.get("location").asText());
    }
  }

  // ── ollamaStream ─────────────────────────────────────────────────────────

  @Nested
  @DisplayName("ollamaStream")
  class OllamaStreamTests {

    private String baseUrl() {
      return "http://localhost:" + wireMock.port();
    }

    private String ndjsonLine(String content, boolean done) throws Exception {
      ObjectMapper m = new ObjectMapper();
      ObjectNode msg = m.createObjectNode().put("role", "assistant").put("content", content);
      ObjectNode chunk = m.createObjectNode().put("done", done);
      chunk.set("message", msg);
      if (done) chunk.put("prompt_eval_count", 5).put("eval_count", 10);
      return m.writeValueAsString(chunk);
    }

    @Test
    @DisplayName("streams NDJSON response and invokes handler for each token")
    void streamsTokens() throws Exception {
      String body =
          ndjsonLine("Hello", false)
              + "\n"
              + ndjsonLine(" world", false)
              + "\n"
              + ndjsonLine("", true)
              + "\n";

      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(
                  aResponse()
                      .withStatus(200)
                      .withHeader("Content-Type", "application/x-ndjson")
                      .withBody(body)));

      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelName()).thenReturn("auto");
      when(localConfig.getDefaultModelTimeout()).thenReturn("30s");
      when(localConfig.getSystemMessage()).thenReturn("You are helpful.");

      List<String> chunks = new ArrayList<>();
      int count =
          protocolUtils.ollamaStream(
              "hello",
              (text, done) -> {
                if (!text.isEmpty()) chunks.add(text);
              });

      assertAll(
          () -> assertEquals(2, count),
          () -> assertTrue(chunks.contains("Hello")),
          () -> assertTrue(chunks.contains(" world")));
    }

    @Test
    @DisplayName("throws IllegalStateException when Ollama returns non-200")
    void throwsOnNon200() {
      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(aResponse().withStatus(503).withBody("Service unavailable")));

      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelName()).thenReturn("auto");
      when(localConfig.getDefaultModelTimeout()).thenReturn("30s");
      when(localConfig.getSystemMessage()).thenReturn("You are helpful.");

      assertThrows(
          IllegalStateException.class,
          () -> protocolUtils.ollamaStream("hello", (text, done) -> {}));
    }

    @Test
    @DisplayName("skips blank lines and malformed JSON without throwing")
    void skipsMalformedLines() throws Exception {
      String body =
          "\n" + "not-json\n" + ndjsonLine("good", false) + "\n" + ndjsonLine("", true) + "\n";

      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(
                  aResponse()
                      .withStatus(200)
                      .withHeader("Content-Type", "application/x-ndjson")
                      .withBody(body)));

      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelName()).thenReturn("auto");
      when(localConfig.getDefaultModelTimeout()).thenReturn("180s");
      when(localConfig.getSystemMessage()).thenReturn("System message.");

      List<String> chunks = new ArrayList<>();
      int count =
          protocolUtils.ollamaStream(
              "test",
              (text, done) -> {
                if (!text.isEmpty()) chunks.add(text);
              });
      assertAll(() -> assertEquals(1, count), () -> assertTrue(chunks.contains("good")));
    }

    @Test
    @DisplayName("uses fallback timeout when timeout string has no 's' suffix")
    void fallbackTimeout() throws Exception {
      String body = ndjsonLine("ok", false) + "\n" + ndjsonLine("", true) + "\n";

      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(
                  aResponse()
                      .withStatus(200)
                      .withHeader("Content-Type", "application/x-ndjson")
                      .withBody(body)));

      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelName()).thenReturn("auto");
      when(localConfig.getDefaultModelTimeout()).thenReturn(null); // no suffix → fallback 180s
      when(localConfig.getSystemMessage()).thenReturn("You are helpful.");

      int count = protocolUtils.ollamaStream("test", (text, done) -> {});
      assertEquals(1, count);
    }

    @Test
    @DisplayName("non-done chunk with empty text: handler called but tokenCount not incremented")
    void nonDoneEmptyTextNotCounted() throws Exception {
      // A chunk with done=false and empty content should invoke handler but NOT increment token
      // count
      String body = ndjsonLine("", false) + "\n" + ndjsonLine("", true) + "\n";

      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(
                  aResponse()
                      .withStatus(200)
                      .withHeader("Content-Type", "application/x-ndjson")
                      .withBody(body)));

      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelName()).thenReturn("auto");
      when(localConfig.getDefaultModelTimeout()).thenReturn("30s");
      when(localConfig.getSystemMessage()).thenReturn("You are helpful.");

      int count = protocolUtils.ollamaStream("test", (text, done) -> {});
      assertEquals(0, count); // no non-empty non-done tokens
    }
  }

  // ── ollamaStream(ArrayNode, modelOverride, handler) ───────────────────────

  @Nested
  @DisplayName("ollamaStream messages-array overload")
  class OllamaStreamArrayOverload {

    private String baseUrl() {
      return "http://localhost:" + wireMock.port();
    }

    private String ndjsonLine(String content, boolean done) throws Exception {
      ObjectMapper m = new ObjectMapper();
      ObjectNode msg = m.createObjectNode().put("role", "assistant").put("content", content);
      ObjectNode chunk = m.createObjectNode().put("done", done);
      chunk.set("message", msg);
      return m.writeValueAsString(chunk);
    }

    private void stubOk() throws Exception {
      String body = ndjsonLine("ok", false) + "\n" + ndjsonLine("", true) + "\n";
      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(
                  aResponse()
                      .withStatus(200)
                      .withHeader("Content-Type", "application/x-ndjson")
                      .withBody(body)));
      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelTimeout()).thenReturn("30s");
      when(localConfig.getSystemMessage()).thenReturn("System.");
    }

    private ArrayNode userMessages(int turns) {
      ArrayNode msgs = mapper.createArrayNode();
      for (int i = 0; i < turns; i++) {
        String role = (i % 2 == 0) ? "user" : "assistant";
        msgs.addObject().put("role", role).put("content", "turn " + i);
      }
      return msgs;
    }

    // The @Value-injected ollamaMaxTurns defaults to 0 without a Spring context; set it
    // explicitly so the trimming logic behaves as it would in production (30).
    private void setMaxTurns(int n) throws Exception {
      java.lang.reflect.Field f = ProtocolUtils.class.getDeclaredField("ollamaMaxTurns");
      f.setAccessible(true);
      f.set(protocolUtils, n);
    }

    @Test
    @DisplayName("non-blank modelOverride is used instead of the default model name")
    void nonBlankOverrideUsed() throws Exception {
      stubOk();
      // modelOverride non-null & non-blank → getDefaultModelName() must NOT be consulted.
      ArrayNode msgs = userMessages(2);
      int count = protocolUtils.ollamaStream(msgs, "override-model", (t, d) -> {});
      assertEquals(1, count);
      com.github.tomakehurst.wiremock.client.WireMock.verify(
          postRequestedFor(urlEqualTo("/api/chat")).withRequestBody(containing("override-model")));
    }

    @Test
    @DisplayName("request disables thinking so reasoning never delays the first token")
    void requestDisablesThinking() throws Exception {
      stubOk();
      protocolUtils.ollamaStream(userMessages(2), "override-model", (t, d) -> {});
      com.github.tomakehurst.wiremock.client.WireMock.verify(
          postRequestedFor(urlEqualTo("/api/chat"))
              .withRequestBody(matchingJsonPath("$.think", equalTo("false"))));
    }

    @Test
    @DisplayName("blank modelOverride falls back to default model name")
    void blankOverrideFallsBack() throws Exception {
      stubOk();
      when(localConfig.getDefaultModelName()).thenReturn("fallback-model");
      // modelOverride is blank → second condition false → uses getDefaultModelName().
      int count = protocolUtils.ollamaStream(userMessages(2), "   ", (t, d) -> {});
      assertEquals(1, count);
      com.github.tomakehurst.wiremock.client.WireMock.verify(
          postRequestedFor(urlEqualTo("/api/chat")).withRequestBody(containing("fallback-model")));
    }

    @Test
    @DisplayName("null modelOverride falls back to default model name")
    void nullOverrideFallsBack() throws Exception {
      stubOk();
      when(localConfig.getDefaultModelName()).thenReturn("fallback-model");
      int count = protocolUtils.ollamaStream(userMessages(2), null, (t, d) -> {});
      assertEquals(1, count);
      com.github.tomakehurst.wiremock.client.WireMock.verify(
          postRequestedFor(urlEqualTo("/api/chat")).withRequestBody(containing("fallback-model")));
    }

    @Test
    @DisplayName("empty messages array: hasSystem=false, msgStart=0, no turns")
    void emptyMessagesNoSystem() throws Exception {
      stubOk();
      setMaxTurns(30);
      // messages.isEmpty() → hasSystem false → msgStart 0; exercises the false arms of L105/L107.
      // modelOverride "x" is non-blank so getDefaultModelName() is never consulted.
      int count = protocolUtils.ollamaStream(mapper.createArrayNode(), "x", (t, d) -> {});
      assertEquals(1, count);
    }

    @Test
    @DisplayName("first message not system: hasSystem=false, all turns kept")
    void firstMessageNotSystem() throws Exception {
      stubOk();
      setMaxTurns(30);
      // First message role="user" (not "system") → hasSystem false → msgStart 0; with maxTurns=30
      // a 2-turn history is not trimmed, so "turn 0" survives in the outgoing body.
      int count = protocolUtils.ollamaStream(userMessages(2), "x", (t, d) -> {});
      assertEquals(1, count);
      com.github.tomakehurst.wiremock.client.WireMock.verify(
          postRequestedFor(urlEqualTo("/api/chat")).withRequestBody(containing("turn 0")));
    }

    @Test
    @DisplayName("history longer than max turns is trimmed to an even tail")
    void trimsLongHistory() throws Exception {
      stubOk();
      setMaxTurns(30);
      // system msg + 35 turns → turns.size()=35 > 30 so the trim branch fires, and drop=5 is odd
      // so it is bumped to 6 (drop % 2 != 0 true branch).
      ArrayNode msgs = mapper.createArrayNode();
      msgs.addObject().put("role", "system").put("content", "sys");
      for (int i = 0; i < 35; i++) {
        msgs.addObject().put("role", (i % 2 == 0) ? "user" : "assistant").put("content", "h" + i);
      }
      int count = protocolUtils.ollamaStream(msgs, "x", (t, d) -> {});
      assertEquals(1, count);
      // After dropping an even 6 from 35, the oldest kept turn is h6 and h0 is gone.
      com.github.tomakehurst.wiremock.client.WireMock.verify(
          postRequestedFor(urlEqualTo("/api/chat"))
              .withRequestBody(containing("\"content\":\"h6\""))
              .withRequestBody(notMatching("(?s).*\"content\":\"h0\".*")));
    }
  }

  // ── parseTimeoutSecs non-suffix value ─────────────────────────────────────

  @Nested
  @DisplayName("ollamaStream timeout parsing")
  class OllamaStreamTimeout {

    private String baseUrl() {
      return "http://localhost:" + wireMock.port();
    }

    @Test
    @DisplayName("non-null timeout string without 's' suffix uses fallback")
    void nonSuffixTimeoutUsesFallback() throws Exception {
      ObjectMapper m = new ObjectMapper();
      ObjectNode msg = m.createObjectNode().put("role", "assistant").put("content", "ok");
      ObjectNode c1 = m.createObjectNode().put("done", false);
      c1.set("message", msg);
      ObjectNode c2 = m.createObjectNode().put("done", true);
      c2.set("message", m.createObjectNode().put("role", "assistant").put("content", ""));
      String body = m.writeValueAsString(c1) + "\n" + m.writeValueAsString(c2) + "\n";

      stubFor(
          post(urlEqualTo("/api/chat"))
              .willReturn(
                  aResponse()
                      .withStatus(200)
                      .withHeader("Content-Type", "application/x-ndjson")
                      .withBody(body)));
      when(localConfig.getDefaultModelUrl()).thenReturn(baseUrl());
      when(localConfig.getDefaultModelName()).thenReturn("auto");
      // Non-null value that does NOT end with "s" → endsWith("s") false branch → fallback used.
      when(localConfig.getDefaultModelTimeout()).thenReturn("120");
      when(localConfig.getSystemMessage()).thenReturn("System.");

      int count = protocolUtils.ollamaStream("hi", (t, d) -> {});
      assertEquals(1, count);
    }
  }

  // ── extractPath relative path branch ──────────────────────────────────────

  @Nested
  @DisplayName("extractPath relative paths via buildToolArguments")
  class ExtractPathRelative {

    @Test
    @DisplayName("extracts a ./ relative path before the absolute pattern")
    void relativePath() {
      // "./src/main" matches the relative-path regex (rel.find() true branch) and must be
      // returned as-is rather than being consumed by the absolute-path branch.
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "review_directory", "please review ./src/main/java");
      assertEquals("./src/main/java", args.path("path").asText());
    }

    @Test
    @DisplayName("extracts a ../ parent-relative path")
    void parentRelativePath() {
      ObjectNode args =
          protocolUtils.buildToolArguments(
              mapper, mcpToolProvider, "review_file", "look at ../sibling/Foo.java");
      assertEquals("../sibling/Foo.java", args.path("path").asText());
    }
  }

  @Nested
  @DisplayName("buildToolArguments — empty parameters branch")
  class BuildToolArgumentsEmptyParams {

    @Test
    @DisplayName("tool found in registry with empty params: falls back to 'input' key")
    void toolWithEmptyParamsList() {
      // A tool that exists in registry but has NO parameters → flatMap returns empty →
      // orElse("input")
      ToolDefinition td =
          ToolDefinition.of(
              "no_param_tool",
              "desc",
              List.of(), // no parameters
              p -> false,
              (args, key) -> mapper.createArrayNode());
      when(mcpToolProvider.toolDefinitions()).thenReturn(List.of(td));

      ObjectNode args =
          protocolUtils.buildToolArguments(mapper, mcpToolProvider, "no_param_tool", "some input");
      assertEquals("some input", args.path("input").asText());
    }
  }

  // ── narrationPrompt ───────────────────────────────────────────────────────

  @Nested
  @DisplayName("narrationPrompt")
  class NarrationPrompt {

    @Test
    @DisplayName("carries the question and forbids a \"Based on…\" opener")
    void withQuestion() {
      String prompt = ProtocolUtils.narrationPrompt("Who stars in VisionQuest?", "Paul Bettany");
      assertAll(
          () -> assertTrue(prompt.startsWith("Question: Who stars in VisionQuest?")),
          () -> assertTrue(prompt.contains("Paul Bettany")),
          () -> assertTrue(prompt.contains("Answer the question")),
          () -> assertTrue(prompt.contains("Do not open with a phrase like")),
          () -> assertTrue(prompt.contains("say so explicitly rather than guessing")),
          () -> assertFalse(prompt.contains("based on this data")));
    }

    @Test
    @DisplayName("null question → plain presentation prompt")
    void nullQuestion() {
      String prompt = ProtocolUtils.narrationPrompt(null, "Comment posted.");
      assertAll(
          () -> assertTrue(prompt.startsWith("Information:")),
          () -> assertFalse(prompt.contains("Question:")),
          () -> assertTrue(prompt.contains("Present this information")),
          () -> assertTrue(prompt.contains("Do not open with a phrase like")));
    }

    @Test
    @DisplayName("blank question → plain presentation prompt")
    void blankQuestion() {
      String prompt = ProtocolUtils.narrationPrompt("   ", "Comment posted.");
      assertTrue(prompt.startsWith("Information:"));
    }
  }
}
