package com.lantz.protocol.ollama;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.mcpserver.config.McpToolProvider;
import com.lantz.protocol.interfaces.DispatchService;
import com.lantz.protocol.interfaces.LocalConfig;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.ProtocolUtils;
import com.lantz.protocol.utils.SessionIdExtractor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@ExtendWith(MockitoExtension.class)
@DisplayName("OllamaService")
class OllamaServiceTest {

  // Real default methods, so resolveStreamingCategory falls through to the stubbed
  // resolveSpecialistCategory.
  @Mock(answer = Answers.CALLS_REAL_METHODS)
  private DispatchService dispatch;

  @Mock private FormatAdapter adapter;
  @Mock private SessionIdExtractor sessionIdExtractor;
  @Mock private LocalConfig localConfig;
  @Mock private ProtocolUtils protocolUtils;
  @Mock private McpToolProvider mcpTools;
  @Mock private HttpServletResponse response;
  @Mock private HttpServletRequest request;

  private OllamaService service;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    service =
        new OllamaService(
            dispatch, dispatch, adapter, sessionIdExtractor, localConfig, protocolUtils, mcpTools);
  }

  @Nested
  @DisplayName("handleVersion")
  class HandleVersion {

    @Test
    @DisplayName("returns 200 with version field")
    void returnsVersion() {
      ResponseEntity<ObjectNode> result = service.handleVersion();
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertNotNull(result.getBody()),
          () -> assertFalse(result.getBody().path("version").isMissingNode()));
    }
  }

  @Nested
  @DisplayName("handlePs")
  class HandlePs {

    @Test
    @DisplayName("returns 200 with empty models array")
    void returnsEmptyPs() {
      ResponseEntity<ObjectNode> result = service.handlePs();
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertNotNull(result.getBody()),
          () -> assertTrue(result.getBody().path("models").isArray()),
          () -> assertEquals(0, result.getBody().path("models").size()));
    }
  }

  @Nested
  @DisplayName("handleMe")
  class HandleMe {

    @Test
    @DisplayName("returns 200 with empty object")
    void returnsEmptyObject() {
      ResponseEntity<ObjectNode> result = service.handleMe();
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertNotNull(result.getBody()),
          () -> assertEquals(0, result.getBody().size()));
    }
  }

  @Nested
  @DisplayName("handleShow")
  class HandleShow {

    @Test
    @DisplayName("returns 200 with model metadata structure")
    void returnsModelMetadata() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      ResponseEntity<ObjectNode> result = service.handleShow(body);
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertNotNull(result.getBody()),
          () -> assertFalse(result.getBody().path("details").isMissingNode()),
          () -> assertFalse(result.getBody().path("modelfile").isMissingNode()));
    }
  }

  @Nested
  @DisplayName("handleModelTags")
  class HandleModelTags {

    @Test
    @DisplayName("returns 200 with models list from localConfig")
    void returnsModelTags() {
      when(localConfig.getModelsList())
          .thenReturn(
              new String[][] {
                {"auto", "General purpose"},
                {"coder", "Code specialist"}
              });
      ResponseEntity<ObjectNode> result = service.handleModelTags();
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertNotNull(result.getBody()),
          () -> assertEquals(2, result.getBody().path("models").size()),
          () -> assertEquals("auto", result.getBody().path("models").get(0).path("name").asText()),
          () ->
              assertEquals(
                  64, result.getBody().path("models").get(0).path("digest").asText().length()));
    }

    @Test
    @DisplayName("returns empty models list when no models configured")
    void emptyModelsList() {
      when(localConfig.getModelsList()).thenReturn(new String[][] {});
      ResponseEntity<ObjectNode> result = service.handleModelTags();
      assertEquals(0, result.getBody().path("models").size());
    }
  }

  // ── handleChat ───────────────────────────────────────────────────────────

  @Nested
  @DisplayName("handleChat")
  class HandleChat {

    @Test
    @DisplayName("non-streaming returns StreamingResponseBody that writes NDJSON done line")
    void nonStreamingWritesDone() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hello");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess1");
      when(mcpTools.findMcpTool("hello")).thenReturn(null);
      when(dispatch.dispatch("hello", "auto", "sess1")).thenReturn("hi there");

      Object result = service.handleChat(body, request, response);

      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertInstanceOf(StreamingResponseBody.class, result),
          () -> assertTrue(ndjson.contains("\"done\":true")),
          () -> assertTrue(ndjson.contains("hi there")));
    }

    @Test
    @DisplayName("streaming (stream=true) invokes chunk handler and writes done line")
    void streamingWritesDone() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("stream me");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess2");
      when(mcpTools.findMcpTool("stream me")).thenReturn(null);

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(eq("stream me"), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("hello", false);
                captor.getValue().handle("", false);
                return 5;
              });

      Object result = service.handleChat(body, request, response);

      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertInstanceOf(StreamingResponseBody.class, result),
          () -> assertTrue(ndjson.contains("\"done\":true")));
    }

    @Test
    @DisplayName("MCP tool match: calls dispatchToolCall and writes image URL")
    void mcpToolImageGeneration() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA))
          .thenReturn("generate an image of a cat");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess3");
      when(mcpTools.findMcpTool("generate an image of a cat")).thenReturn("generate_image");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode().put("prompt", "a cat"));

      ArrayNode toolResult = mapper.createArrayNode();
      toolResult
          .addObject()
          .put("type", "text")
          .put("text", "Image generated successfully\nURL: http://localhost:8080/images/cat.png");
      when(mcpTools.dispatchToolCall(eq("generate_image"), any(), any())).thenReturn(toolResult);
      when(protocolUtils.extractTextFromToolResult(toolResult))
          .thenReturn("Image generated successfully\nURL: http://localhost:8080/images/cat.png");

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertInstanceOf(StreamingResponseBody.class, result),
          () -> assertTrue(ndjson.contains("\"done\":true")));
    }

    @Test
    @DisplayName("MCP tool match: non-image result streams narration with chunk handler invoked")
    void mcpToolNonImageNarration() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA))
          .thenReturn("what is the weather in Tampa?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess4");
      when(mcpTools.findMcpTool("what is the weather in Tampa?"))
          .thenReturn("get_weather_forecast");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode().put("location", "Tampa"));

      ArrayNode toolResult = mapper.createArrayNode();
      toolResult.addObject().put("type", "text").put("text", "# Weather for Tampa\n72°F sunny");
      when(mcpTools.dispatchToolCall(eq("get_weather_forecast"), any(), any()))
          .thenReturn(toolResult);
      when(protocolUtils.extractTextFromToolResult(toolResult))
          .thenReturn("# Weather for Tampa\n72°F sunny");

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(String.class), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("72 and sunny", false);
                captor.getValue().handle("", false);
                return 10;
              });

      Object result = service.handleChat(body, request, response);
      assertInstanceOf(StreamingResponseBody.class, result);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"done\":true"));
      verify(protocolUtils)
          .ollamaStream(
              startsWith("Question: what is the weather in Tampa?"),
              any(com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class));
    }
  }

  @Nested
  @DisplayName("findMcpToolInMessageHistory — context-aware tool detection")
  class FindMcpToolInMessageHistory {

    @Test
    @DisplayName("detects tool when prior user message combined with current prompt matches")
    void detectsToolFromPriorUserMessage() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);
      ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "what is the weather in Tampa?");
      messages.addObject().put("role", "assistant").put("content", "Tampa is 72°F and sunny.");
      messages.addObject().put("role", "user").put("content", "what about in Orlando?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA))
          .thenReturn("what about in Orlando?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-ctx");
      // bare prompt does not match
      when(mcpTools.findMcpTool("what about in Orlando?")).thenReturn(null);
      // combined with prior user message (prior first, current second), it matches
      when(mcpTools.findMcpTool("what is the weather in Tampa?\nwhat about in Orlando?"))
          .thenReturn("get_weather_forecast");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode().put("location", "Orlando"));

      ArrayNode toolResult = mapper.createArrayNode();
      toolResult.addObject().put("type", "text").put("text", "Orlando: 80°F sunny");
      when(mcpTools.dispatchToolCall(eq("get_weather_forecast"), any(), any()))
          .thenReturn(toolResult);
      when(protocolUtils.extractTextFromToolResult(toolResult)).thenReturn("Orlando: 80°F sunny");
      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(String.class), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("80 and sunny", false);
                return 5;
              });

      Object result = service.handleChat(body, request, response);
      assertInstanceOf(StreamingResponseBody.class, result);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"done\":true"));
    }

    @Test
    @DisplayName("skips non-user messages and ignores blank prior content")
    void skipsBlankPriorContent() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);
      ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "");
      messages.addObject().put("role", "user").put("content", "what about now?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("what about now?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-blank");
      when(mcpTools.findMcpTool(any())).thenReturn(null);

      Object result = service.handleChat(body, request, response);
      assertInstanceOf(StreamingResponseBody.class, result);
    }

    @Test
    @DisplayName("returns null when messages array is empty — no prior context")
    void emptyMessagesArrayNoContext() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);
      body.putArray("messages"); // empty

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hello");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-empty");
      when(mcpTools.findMcpTool("hello")).thenReturn(null);

      Object result = service.handleChat(body, request, response);
      assertInstanceOf(StreamingResponseBody.class, result);
    }
  }

  /**
   * End-to-end test using the real keyword predicate for get_weather_forecast.
   *
   * <p>Replicates McpClientSupport.predicateFromName("get_weather_forecast") which derives keywords
   * ["weather", "forecast"] from the tool name. Verifies that a follow-up prompt with no weather
   * keywords triggers the tool when the prior user message in the history has weather keywords.
   */
  @Nested
  @DisplayName("weather follow-up — real predicate end-to-end")
  class WeatherFollowUpRealPredicate {

    @Test
    @DisplayName(
        "'what about in Tampa?' triggers weather tool when prior message contains 'weather'")
    void followUpPromptTriggersWeatherToolViaHistory() throws Exception {
      // Real predicate — replicates McpClientSupport.predicateFromName("get_weather_forecast")
      java.util.function.Predicate<String> weatherPredicate =
          p ->
              p != null
                  && (p.toLowerCase().contains("weather") || p.toLowerCase().contains("forecast"));

      com.lantz.mcpserver.config.McpToolProvider realTools =
          () ->
              java.util.List.of(
                  com.lantz.mcpserver.pojo.ToolDefinition.of(
                      "get_weather_forecast",
                      "Get current weather and forecast for a location.",
                      java.util.List.of(
                          new com.lantz.mcpserver.pojo.ToolParameter(
                              "location", "The city or location name.")),
                      weatherPredicate,
                      (args, sid) -> {
                        com.fasterxml.jackson.databind.node.JsonNodeFactory f =
                            com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;
                        return f.arrayNode()
                            .add(
                                f.objectNode()
                                    .put("type", "text")
                                    .put("text", "Tampa: 80°F sunny"));
                      }));

      OllamaService svc =
          new OllamaService(
              dispatch,
              dispatch,
              adapter,
              sessionIdExtractor,
              localConfig,
              protocolUtils,
              realTools);

      // Simulate OpenWebUI sending the full conversation on the second turn
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "brainiac");
      body.put("stream", false);
      ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "what is the weather in Tampa?");
      messages.addObject().put("role", "assistant").put("content", "Tampa is 75°F and sunny.");
      // Follow-up: no weather keywords in this prompt
      messages.addObject().put("role", "user").put("content", "what about in Tampa?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA))
          .thenReturn("what about in Tampa?");
      when(adapter.extractModel(body)).thenReturn("brainiac");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-weather-followup");
      when(protocolUtils.buildToolArguments(any(), any(), eq("get_weather_forecast"), any()))
          .thenReturn(mapper.createObjectNode().put("location", "Tampa"));
      when(protocolUtils.extractTextFromToolResult(any())).thenReturn("Tampa: 80°F sunny");
      lenient()
          .when(protocolUtils.ollamaStream(any(String.class), any()))
          .thenAnswer(
              inv -> {
                com.lantz.protocol.utils.ProtocolUtils.ChunkHandler h = inv.getArgument(1);
                h.handle("It's 80°F and sunny in Tampa!", false);
                return 5;
              });

      Object result = svc.handleChat(body, request, response);
      assertInstanceOf(StreamingResponseBody.class, result);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertTrue(
          ndjson.contains("\"done\":true"),
          "Expected weather tool to fire for follow-up prompt; got NDJSON: " + ndjson);
    }
  }

  @Nested
  @DisplayName("handleChat specialist and fallback routing")
  class HandleChatRouting {

    @Test
    @DisplayName("streaming with specialist category: routes by category and writes chunk + done")
    void streamingSpecialistCategory() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "coder");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("write a sort");
      when(adapter.extractModel(body)).thenReturn("coder");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessSpec");
      when(mcpTools.findMcpTool("write a sort")).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("coder")).thenReturn("code");
      when(dispatch.routeByCategory("code", "sessSpec", "write a sort"))
          .thenReturn("sorted output");

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);

      assertAll(
          () -> assertInstanceOf(StreamingResponseBody.class, result),
          () -> assertTrue(ndjson.contains("sorted output")),
          () -> assertTrue(ndjson.contains("\"done\":false")),
          () -> assertTrue(ndjson.contains("\"done\":true")),
          () -> verify(dispatch).routeByCategory("code", "sessSpec", "write a sort"));
    }

    @Test
    @DisplayName("streaming auto: classified with the prompt, a specialist result routes to it")
    void streamingAutoClassifiedToSpecialist() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("What is IDIC?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessAuto");
      when(mcpTools.findMcpTool("What is IDIC?")).thenReturn(null);
      when(dispatch.resolveStreamingCategory("auto", "What is IDIC?")).thenReturn("rag");
      when(dispatch.routeByCategory("rag", "sessAuto", "What is IDIC?")).thenReturn("IDIC answer");

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);

      assertTrue(out.toString(StandardCharsets.UTF_8).contains("IDIC answer"));
    }

    @Test
    @DisplayName("streaming specialist: each streamed piece becomes its own chunk, empties skipped")
    void streamingSpecialistWritesOneChunkPerPiece() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "rag");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("What is IDIC?");
      when(adapter.extractModel(body)).thenReturn("rag");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessStream");
      when(mcpTools.findMcpTool("What is IDIC?")).thenReturn(null);
      when(dispatch.resolveStreamingCategory("rag", "What is IDIC?")).thenReturn("rag");
      doAnswer(
              inv -> {
                java.util.function.Consumer<String> emit = inv.getArgument(3);
                emit.accept("Infinite ");
                emit.accept("");
                emit.accept(null);
                emit.accept("Diversity");
                return null;
              })
          .when(dispatch)
          .streamByCategory(eq("rag"), eq("sessStream"), eq("What is IDIC?"), any());

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String[] lines = out.toString(StandardCharsets.UTF_8).split("\n");

      assertAll(
          () -> assertEquals(3, lines.length),
          () -> assertTrue(lines[0].contains("\"content\":\"Infinite \"")),
          () -> assertTrue(lines[1].contains("\"content\":\"Diversity\"")),
          () -> assertTrue(lines[2].contains("\"done\":true")));
    }

    @Test
    @DisplayName("streaming specialist: a failed write surfaces as UncheckedIOException")
    void streamingSpecialistWriteFailure() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "rag");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("q");
      when(adapter.extractModel(body)).thenReturn("rag");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessFail");
      when(mcpTools.findMcpTool("q")).thenReturn(null);
      when(dispatch.resolveStreamingCategory("rag", "q")).thenReturn("rag");
      when(dispatch.routeByCategory("rag", "sessFail", "q")).thenReturn("answer");

      StreamingResponseBody result =
          (StreamingResponseBody) service.handleChat(body, request, response);
      java.io.OutputStream broken =
          new java.io.OutputStream() {
            @Override
            public void write(int b) throws java.io.IOException {
              throw new java.io.IOException("client gone");
            }
          };

      assertThrows(java.io.UncheckedIOException.class, () -> result.writeTo(broken));
    }

    @Test
    @DisplayName("streaming with no specialist but fallback category set: routes to fallback")
    void streamingFallbackCategory() throws Exception {
      // Set the private @Value-injected fallback category that Spring would normally populate.
      java.lang.reflect.Field f = OllamaService.class.getDeclaredField("ollamaFallbackCategory");
      f.setAccessible(true);
      f.set(service, "rag");

      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hello there");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessFb");
      when(mcpTools.findMcpTool("hello there")).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("auto")).thenReturn(null);
      when(dispatch.routeByCategory("rag", "sessFb", "hello there")).thenReturn("rag answer");

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);

      assertAll(
          () -> assertTrue(ndjson.contains("rag answer")),
          () -> assertTrue(ndjson.contains("\"done\":true")),
          () -> verify(dispatch).routeByCategory("rag", "sessFb", "hello there"));
    }

    @Test
    @DisplayName("fallback set but model is served by the fast node: streams it, no fallback")
    void fastModelBypassesFallback() throws Exception {
      java.lang.reflect.Field f = OllamaService.class.getDeclaredField("ollamaFallbackCategory");
      f.setAccessible(true);
      f.set(service, "brainiac");

      ObjectNode body = mapper.createObjectNode();
      body.put("model", "fast");
      body.put("stream", true);
      body.putArray("messages").addObject().put("role", "user").put("content", "hi");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hi");
      when(adapter.extractModel(body)).thenReturn("fast");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessFast");
      when(mcpTools.findMcpTool("hi")).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("fast")).thenReturn(null);
      // The "fast" alias resolves to the fast node's real model name.
      when(dispatch.fastStreamModel("fast")).thenReturn(java.util.Optional.of("fast-model"));

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(ArrayNode.class), eq("fast-model"), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("streamed", false);
                return 1;
              });

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertTrue(ndjson.contains("streamed")),
          () -> verify(dispatch, never()).routeByCategory(anyString(), anyString(), anyString()),
          () -> verify(protocolUtils).ollamaStream(any(ArrayNode.class), eq("fast-model"), any()));
    }

    @Test
    @DisplayName("fallback set but model is known on another node: dispatches it, no fallback")
    void knownModelDispatchesInsteadOfFallback() throws Exception {
      java.lang.reflect.Field f = OllamaService.class.getDeclaredField("ollamaFallbackCategory");
      f.setAccessible(true);
      f.set(service, "brainiac");

      ObjectNode body = mapper.createObjectNode();
      body.put("model", "big-model:70b");
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("explain");
      when(adapter.extractModel(body)).thenReturn("big-model:70b");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessKnown");
      when(mcpTools.findMcpTool("explain")).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("big-model:70b")).thenReturn(null);
      when(dispatch.isKnownModel("big-model:70b")).thenReturn(true);
      when(dispatch.dispatch("explain", "big-model:70b", "sessKnown")).thenReturn("routed answer");

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertTrue(ndjson.contains("routed answer")),
          () -> assertTrue(ndjson.contains("\"done\":true")),
          () -> verify(dispatch).dispatch("explain", "big-model:70b", "sessKnown"),
          () -> verify(dispatch, never()).routeByCategory(anyString(), anyString(), anyString()));
    }

    @Test
    @DisplayName("blank fallback category is treated as no fallback (falls through to streaming)")
    void blankFallbackCategoryFallsThrough() throws Exception {
      // ollamaFallbackCategory non-null but blank → `!isBlank()` false branch → no fallback route;
      // falls through to the messages-array streaming path.
      java.lang.reflect.Field f = OllamaService.class.getDeclaredField("ollamaFallbackCategory");
      f.setAccessible(true);
      f.set(service, "   ");

      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", true);
      body.putArray("messages").addObject().put("role", "user").put("content", "hi");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hi");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessBlankFb");
      when(mcpTools.findMcpTool("hi")).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("auto")).thenReturn(null);

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(ArrayNode.class), eq("auto"), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("streamed", false);
                return 1;
              });

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertTrue(ndjson.contains("streamed")),
          () -> verify(dispatch, never()).routeByCategory(anyString(), anyString(), anyString()),
          () -> verify(protocolUtils).ollamaStream(any(ArrayNode.class), eq("auto"), any()));
    }

    @Test
    @DisplayName(
        "streaming, no specialist, no fallback: streams messages array via ollamaStream overload")
    void streamingMessagesArrayPath() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", true);
      ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "hi");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hi");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessMsgs");
      when(mcpTools.findMcpTool("hi")).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("auto")).thenReturn(null);

      // The messages-array overload (ArrayNode, String, ChunkHandler) is what this path calls.
      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(ArrayNode.class), eq("auto"), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("streamed token", false);
                captor.getValue().handle("", false);
                // done=true chunk: the `!done` guard must skip it (no "FINAL" line written).
                captor.getValue().handle("FINAL", true);
                return 6;
              });

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);

      assertAll(
          () -> assertTrue(ndjson.contains("streamed token")),
          () -> assertFalse(ndjson.contains("\"content\":\"FINAL\"")),
          () -> assertTrue(ndjson.contains("\"done\":true")),
          () -> verify(protocolUtils).ollamaStream(any(ArrayNode.class), eq("auto"), any()));
    }

    @Test
    @DisplayName("MCP tool match: progress sink emits per-chunk status before tool result")
    void mcpToolProgressSinkEmitsStatus() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA))
          .thenReturn("review the project directory");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessProg");
      when(mcpTools.findMcpTool("review the project directory")).thenReturn("review_directory");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode().put("path", "."));

      ArrayNode toolResult = mapper.createArrayNode();
      toolResult.addObject().put("type", "text").put("text", "Review complete: looks good");
      // While the tool runs, drive the bound ProgressContext sink to emit a status chunk so the
      // progress lambda (and its NDJSON write) is exercised.
      when(mcpTools.dispatchToolCall(eq("review_directory"), any(), any()))
          .thenAnswer(
              inv -> {
                com.lantz.protocol.interfaces.ProgressContext.get().accept("Processing 1 of 3...");
                return toolResult;
              });
      when(protocolUtils.extractTextFromToolResult(toolResult))
          .thenReturn("Review complete: looks good");

      // Non-image result → narration is streamed via the String overload.
      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(String.class), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("All good.", false);
                return 3;
              });

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);

      assertAll(
          () -> assertTrue(ndjson.contains("Processing 1 of 3..."), "progress status emitted"),
          () -> assertTrue(ndjson.contains("All good."), "narration streamed"),
          () -> assertTrue(ndjson.contains("\"done\":true")),
          // The sink must be cleared after the tool call (finally block).
          () ->
              assertFalse(
                  com.lantz.protocol.interfaces.ProgressContext.isSet(),
                  "ProgressContext sink must be cleared after dispatch"));
    }

    @Test
    @DisplayName("null session id from extractor is replaced with a generated UUID")
    void nullSessionIdGeneratesUuid() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("hello");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      // extractor returns null → service must synthesize a UUID session id (L112 false branch).
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(mcpTools.findMcpTool("hello")).thenReturn(null);
      when(dispatch.dispatch(eq("hello"), eq("auto"), anyString())).thenReturn("hi there");

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);

      // dispatch must have been called with a non-null, non-blank generated session id.
      org.mockito.ArgumentCaptor<String> sidCaptor =
          org.mockito.ArgumentCaptor.forClass(String.class);
      verify(dispatch).dispatch(eq("hello"), eq("auto"), sidCaptor.capture());
      assertAll(
          () -> assertNotNull(sidCaptor.getValue()),
          () -> assertFalse(sidCaptor.getValue().isBlank()),
          () -> assertTrue(out.toString(StandardCharsets.UTF_8).contains("hi there")));
    }

    @Test
    @DisplayName("image-generation result with no URL line displays the raw tool text")
    void imageResultWithoutUrlLine() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("draw a cat");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessImg");
      when(mcpTools.findMcpTool("draw a cat")).thenReturn("generate_image");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode().put("prompt", "a cat"));

      // "Image generated successfully" present but NO "URL:" line → the for-loop never breaks
      // (startsWith false for every line) and url stays blank → url.isBlank() true branch →
      // the raw toolText is displayed verbatim.
      String toolText = "Image generated successfully\nbut the url is missing entirely";
      ArrayNode toolResult = mapper.createArrayNode();
      toolResult.addObject().put("type", "text").put("text", toolText);
      when(mcpTools.dispatchToolCall(eq("generate_image"), any(), any())).thenReturn(toolResult);
      when(protocolUtils.extractTextFromToolResult(toolResult)).thenReturn(toolText);

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertTrue(ndjson.contains("but the url is missing entirely")),
          () -> assertFalse(ndjson.contains("View it at:")),
          () -> assertTrue(ndjson.contains("\"done\":true")));
    }

    @Test
    @DisplayName("narration chunk handler ignores done=true chunk (no extra message written)")
    void narrationIgnoresDoneChunk() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("weather Tampa");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessDone");
      when(mcpTools.findMcpTool("weather Tampa")).thenReturn("get_weather_forecast");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode().put("location", "Tampa"));

      ArrayNode toolResult = mapper.createArrayNode();
      toolResult.addObject().put("type", "text").put("text", "# Weather for Tampa\n72F");
      when(mcpTools.dispatchToolCall(eq("get_weather_forecast"), any(), any()))
          .thenReturn(toolResult);
      when(protocolUtils.extractTextFromToolResult(toolResult))
          .thenReturn("# Weather for Tampa\n72F");

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(any(String.class), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("nice", false);
                // done=true with non-empty text must be ignored by the `!done` guard (L209).
                captor.getValue().handle("IGNORED", true);
                return 1;
              });

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertTrue(ndjson.contains("nice")),
          () -> assertFalse(ndjson.contains("IGNORED"), "done=true chunk must not be written"));
    }

    @Test
    @DisplayName("MCP tool dispatch throwing is swallowed; done marker still written")
    void mcpToolDispatchThrows() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OLLAMA)).thenReturn("do the thing");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sessErr");
      when(mcpTools.findMcpTool("do the thing")).thenReturn("some_tool");
      when(protocolUtils.buildToolArguments(any(), any(), any(), any()))
          .thenReturn(mapper.createObjectNode());
      when(mcpTools.dispatchToolCall(eq("some_tool"), any(), any()))
          .thenThrow(new RuntimeException("boom"));

      Object result = service.handleChat(body, request, response);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);

      assertAll(
          () -> assertTrue(ndjson.contains("\"done\":true"), "done marker written despite error"),
          () ->
              assertFalse(
                  com.lantz.protocol.interfaces.ProgressContext.isSet(),
                  "sink cleared even when dispatch throws"));
    }
  }

  @Nested
  @DisplayName("handleGenerate")
  class HandleGenerate {

    @Test
    @DisplayName("dispatches and returns response when stream=false")
    void nonStreamingGenerate() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("prompt", "write a haiku");
      body.put("stream", false);
      when(dispatch.dispatch(eq("write a haiku"), eq("auto"), anyString()))
          .thenReturn("haiku response");

      Object result = service.handleGenerate(body, response);

      assertInstanceOf(ResponseEntity.class, result);
      @SuppressWarnings("unchecked")
      ResponseEntity<ObjectNode> entity = (ResponseEntity<ObjectNode>) result;
      assertAll(
          () -> assertEquals(HttpStatus.OK, entity.getStatusCode()),
          () -> assertEquals("haiku response", entity.getBody().path("response").asText()),
          () -> assertTrue(entity.getBody().path("done").asBoolean()));
    }

    @Test
    @DisplayName("streaming path invokes chunk handler and writes NDJSON")
    void streamingGenerateWritesChunks() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("model", "auto");
      body.put("prompt", "stream me");
      // No stream field — defaults to true

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(eq("stream me"), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("token1", false);
                captor.getValue().handle("", false);
                // done=true chunk must be skipped by the `!done` guard (L418 false branch).
                captor.getValue().handle("FINAL", true);
                return 3;
              });

      Object result = service.handleGenerate(body, response);

      assertAll(
          () -> assertFalse(result instanceof ResponseEntity),
          () -> assertInstanceOf(StreamingResponseBody.class, result));
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ((StreamingResponseBody) result).writeTo(out);
      String ndjson = out.toString(StandardCharsets.UTF_8);
      assertAll(
          () -> assertTrue(ndjson.contains("\"done\":true")),
          () -> assertTrue(ndjson.contains("token1")),
          () -> assertFalse(ndjson.contains("\"response\":\"FINAL\"")));
    }
  }
}
