package com.lantz.protocol.anthropic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.mcpserver.config.McpToolProvider;
import com.lantz.mcpserver.pojo.ToolDefinition;
import com.lantz.mcpserver.pojo.ToolParameter;
import com.lantz.protocol.interfaces.DispatchService;
import com.lantz.protocol.interfaces.LocalConfig;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.ProtocolUtils;
import com.lantz.protocol.utils.SessionIdExtractor;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.util.List;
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@ExtendWith(MockitoExtension.class)
@DisplayName("AnthropicService")
class AnthropicServiceTest {

  // Real default methods, so resolveStreamingCategory falls through to the stubbed
  // resolveSpecialistCategory.
  @Mock(answer = Answers.CALLS_REAL_METHODS)
  private DispatchService dispatch;

  @Mock private FormatAdapter adapter;
  @Mock private SessionIdExtractor sessionIdExtractor;
  @Mock private AnthropicUtils utils;
  @Mock private ProtocolUtils protocolUtils;
  @Mock private LocalConfig localConfig;
  @Mock private HttpServletRequest request;

  private AnthropicService service;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    service =
        new AnthropicService(
            dispatch, protocolUtils, localConfig, adapter, sessionIdExtractor, utils);
  }

  /** Adds an assistant tool_use block for the weather tool so needsNarration() returns true. */
  private void addWeatherToolUseBlock(ObjectNode body) {
    ArrayNode messages = (ArrayNode) body.get("messages");
    if (messages == null) messages = body.putArray("messages");
    ObjectNode assistantMsg = messages.addObject();
    assistantMsg.put("role", "assistant");
    ObjectNode toolUseBlock = assistantMsg.putArray("content").addObject();
    toolUseBlock.put("type", "tool_use");
    toolUseBlock.put("id", "toolu_test");
    toolUseBlock.put("name", "mcp__weather-service__get_weather_forecast");
    toolUseBlock.putObject("input");
  }

  /**
   * Stubs dispatch.getMcpTools() to return a provider with the weather tool (needsNarration=true).
   */
  private void stubWeatherMcpTools() {
    ToolDefinition weatherTool =
        new ToolDefinition(
            "get_weather_forecast",
            "weather",
            List.of(new ToolParameter("location", "city")),
            p -> true,
            (a, k) -> null,
            "mcpsample") {
          @Override
          public boolean needsNarration() {
            return true;
          }
        };
    McpToolProvider provider = () -> List.of(weatherTool);
    when(dispatch.getMcpTools()).thenReturn(provider);
  }

  // ── handleMessages non-streaming ──────────────────────────────────────────

  @Nested
  @DisplayName("handleMessages")
  class HandleMessages {

    @Test
    @DisplayName("non-streaming: dispatches and wraps in Anthropic format")
    void nonStreamingDispatch() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn("sk-ant-test");
      when(sessionIdExtractor.extract(request, null, "sk-ant-test")).thenReturn("sess1");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn("hello");
      when(utils.extractSlashCommandTool("hello")).thenReturn(null);
      when(utils.stripSystemReminders("hello")).thenReturn("hello");
      when(dispatch.dispatch("hello", "auto", "sess1")).thenReturn("hi there");
      ObjectNode wrapped = mapper.createObjectNode().put("type", "message");
      when(adapter.wrapAnthropic("hi there", "auto")).thenReturn(wrapped);

      Object result = service.handleMessages(body, request);

      @SuppressWarnings("unchecked")
      ResponseEntity<ObjectNode> entity = (ResponseEntity<ObjectNode>) result;
      assertAll(
          () -> assertInstanceOf(ResponseEntity.class, result),
          () -> assertEquals(HttpStatus.OK, entity.getStatusCode()),
          () -> verify(dispatch).dispatch("hello", "auto", "sess1"));
    }

    @Test
    @DisplayName("streaming without specialist: returns SseEmitter")
    void streamingFastPath() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess2");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn("hello");
      when(utils.extractSlashCommandTool("hello")).thenReturn(null);
      when(utils.stripSystemReminders("hello")).thenReturn("hello");
      when(dispatch.resolveSpecialistCategory("auto")).thenReturn(null);

      Object result = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, result);
    }

    @Test
    @DisplayName("streaming with specialist category: returns SseEmitter")
    void streamingSpecialistPath() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractModel(body)).thenReturn("coder");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess3");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn("write a sort");
      when(utils.extractSlashCommandTool("write a sort")).thenReturn(null);
      when(utils.stripSystemReminders("write a sort")).thenReturn("write a sort");
      when(dispatch.resolveSpecialistCategory("coder")).thenReturn("code");
      when(dispatch.findMcpTool("write a sort")).thenReturn(null);
      when(dispatch.routeByCategory(eq("code"), anyString(), eq("write a sort")))
          .thenReturn("code output");

      Object result = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, result);
    }

    @Test
    @DisplayName("specialist alias matching a tool emits tool_use instead of routing to agent")
    void specialistAliasToolDetectionBypassesSpecialist() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractModel(body)).thenReturn("strong");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-alias-tool");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC))
          .thenReturn("what is the weather in Tampa");
      when(utils.extractSlashCommandTool("what is the weather in Tampa")).thenReturn(null);
      when(utils.stripSystemReminders("what is the weather in Tampa"))
          .thenReturn("what is the weather in Tampa");
      when(dispatch.resolveSpecialistCategory("strong")).thenReturn("strong");
      when(dispatch.findMcpTool("what is the weather in Tampa")).thenReturn("get_weather_forecast");

      Object result = service.handleMessages(body, request);

      assertInstanceOf(SseEmitter.class, result);
      // specialist agent must NOT be called — tool_use path short-circuits before routeByCategory
      verify(dispatch, never()).routeByCategory(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName(
        "output_config with specialist model still runs tool detection (falls through if no match)")
    void outputConfigSpecialistModelRunsToolDetection() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      body.putObject("output_config"); // Claude Code sends this on regular chat too

      when(adapter.extractModel(body)).thenReturn("strong");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-meta");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC))
          .thenReturn("generate a title for this conversation");
      when(utils.extractSlashCommandTool(anyString())).thenReturn(null);
      when(utils.stripSystemReminders(anyString()))
          .thenReturn("generate a title for this conversation");
      when(dispatch.resolveSpecialistCategory("strong")).thenReturn("strong");
      // Tool detection runs but prompt doesn't match any tool
      when(dispatch.findMcpTool(anyString())).thenReturn(null);
      when(dispatch.routeByCategory(eq("strong"), anyString(), anyString()))
          .thenReturn("{\"title\":\"Check Tampa weather\"}");

      Object result = service.handleMessages(body, request);

      assertInstanceOf(SseEmitter.class, result);
      // specialist models always run tool detection even with output_config
      verify(dispatch).findMcpTool(anyString());
      // no tool match → falls through to specialist route
      verify(dispatch).routeByCategory(eq("strong"), anyString(), anyString());
    }

    @Test
    @DisplayName("streaming auto: classified with the prompt, a specialist result routes to it")
    void streamingAutoClassifiedToSpecialist() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-auto");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn("What is IDIC?");
      when(utils.extractSlashCommandTool("What is IDIC?")).thenReturn(null);
      when(utils.stripSystemReminders("What is IDIC?")).thenReturn("What is IDIC?");
      when(dispatch.resolveStreamingCategory("auto", "What is IDIC?")).thenReturn("rag");
      when(dispatch.findMcpTool("What is IDIC?")).thenReturn(null);
      when(dispatch.routeByCategory(eq("rag"), anyString(), eq("What is IDIC?")))
          .thenReturn("IDIC answer");

      Object result = service.handleMessages(body, request);

      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch).routeByCategory(eq("rag"), anyString(), eq("What is IDIC?"));
    }

    @Test
    @DisplayName("streaming auto with output_config: meta-request is not classified")
    void streamingAutoOutputConfigSkipsClassification() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      body.putObject("output_config");

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-title");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC))
          .thenReturn("generate a title for this conversation");
      when(utils.extractSlashCommandTool(anyString())).thenReturn(null);
      when(utils.stripSystemReminders(anyString()))
          .thenReturn("generate a title for this conversation");

      Object result = service.handleMessages(body, request);

      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch, never()).resolveStreamingCategory(anyString(), anyString());
      verify(dispatch, never()).routeByCategory(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName(
        "specialist dedup: second in-flight request returns SseEmitter immediately without blocking Tomcat thread")
    void specialistDedupInFlightReturnsSseImmediately() throws Exception {
      // Simulate a long-running first request by blocking routeByCategory on a latch.
      java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      when(adapter.extractModel(body)).thenReturn("strong");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-dedup-inflight");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn("big query");
      when(utils.extractSlashCommandTool("big query")).thenReturn(null);
      when(utils.stripSystemReminders("big query")).thenReturn("big query");
      when(dispatch.resolveSpecialistCategory("strong")).thenReturn("strong");
      when(dispatch.findMcpTool("big query")).thenReturn(null);
      when(dispatch.routeByCategory(eq("strong"), anyString(), eq("big query")))
          .thenAnswer(
              inv -> {
                started.countDown();
                release.await();
                return "real response";
              });

      // Start first request in background
      java.util.concurrent.Future<?> first =
          java.util.concurrent.Executors.newSingleThreadExecutor()
              .submit(() -> service.handleMessages(body, request));
      started.await(); // wait until first is inside routeByCategory

      // Second request (same session + category) — must return SseEmitter without blocking
      long t0 = System.currentTimeMillis();
      Object second = service.handleMessages(body, request);
      long elapsed = System.currentTimeMillis() - t0;

      assertInstanceOf(SseEmitter.class, second);
      // Should return in well under 1s — the wait happens inside the SSE async task, not here
      assertTrue(elapsed < 1000, "handleMessages blocked Tomcat thread for " + elapsed + "ms");

      release.countDown();
      first.get(5, java.util.concurrent.TimeUnit.SECONDS);

      // routeByCategory invoked only once (dedup suppressed the second call)
      verify(dispatch, times(1)).routeByCategory(eq("strong"), anyString(), eq("big query"));
    }

    @Test
    @DisplayName("specialist dedup: entry evicted after completion so next request runs fresh")
    void specialistDedupEvictsEntryAfterCompletion() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      when(adapter.extractModel(body)).thenReturn("strong");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-dedup-evict");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn("small query");
      when(utils.extractSlashCommandTool("small query")).thenReturn(null);
      when(utils.stripSystemReminders("small query")).thenReturn("small query");
      when(dispatch.resolveSpecialistCategory("strong")).thenReturn("strong");
      when(dispatch.findMcpTool("small query")).thenReturn(null);
      when(dispatch.routeByCategory(eq("strong"), anyString(), eq("small query")))
          .thenReturn("fast response");

      // First request completes synchronously — finally block evicts the map entry.
      Object first = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, first);

      // Second request: entry is gone, so a fresh future is created and routeByCategory runs again.
      Object second = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, second);

      verify(dispatch, times(2)).routeByCategory(eq("strong"), anyString(), eq("small query"));
    }

    @Test
    @DisplayName("tool_result follow-up non-streaming: dispatches narration")
    void toolResultFollowUpNonStreaming() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      addWeatherToolUseBlock(body);
      stubWeatherMcpTools();

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess4");
      when(utils.extractToolResultText(body)).thenReturn("tool result text");

      ObjectNode wrapped = mapper.createObjectNode().put("type", "message");
      when(dispatch.dispatch(anyString(), eq("auto"), anyString())).thenReturn("narrated response");
      when(adapter.wrapAnthropic(eq("narrated response"), eq("auto"))).thenReturn(wrapped);

      Object result = service.handleMessages(body, request);

      assertInstanceOf(ResponseEntity.class, result);
    }

    @Test
    @DisplayName("slash-command with command-args: uses args as prompt")
    void slashCommandWithArgs() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess5");
      when(utils.extractToolResultText(body)).thenReturn(null);
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC))
          .thenReturn(
              "<command-name>mcp__cluster__generate_image</command-name><command-args>a sunset</command-args>");
      when(utils.extractSlashCommandTool(anyString())).thenReturn("generate_image");
      when(utils.extractSlashCommandArgs(anyString())).thenReturn("a sunset");
      when(dispatch.dispatch(eq("a sunset"), eq("auto"), eq("sess5"))).thenReturn("image url");
      ObjectNode wrapped = mapper.createObjectNode().put("type", "message");
      when(adapter.wrapAnthropic("image url", "auto")).thenReturn(wrapped);

      Object result = service.handleMessages(body, request);

      assertAll(
          () -> assertInstanceOf(ResponseEntity.class, result),
          () -> verify(dispatch).dispatch("a sunset", "auto", "sess5"));
    }

    @Test
    @DisplayName("slash-command with inline args when command-args absent")
    void slashCommandWithInlineArgs() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess6");
      when(utils.extractToolResultText(body)).thenReturn(null);
      String rawPrompt = "/mcp__cluster__generate_image a sunset over water";
      when(adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC)).thenReturn(rawPrompt);
      when(utils.extractSlashCommandTool(rawPrompt)).thenReturn("generate_image");
      when(utils.extractSlashCommandArgs(rawPrompt)).thenReturn(null);
      when(utils.extractInlineSlashCommandArgs(rawPrompt)).thenReturn("a sunset over water");
      when(dispatch.dispatch(eq("a sunset over water"), eq("auto"), eq("sess6"))).thenReturn("ok");
      ObjectNode wrapped = mapper.createObjectNode();
      when(adapter.wrapAnthropic("ok", "auto")).thenReturn(wrapped);

      service.handleMessages(body, request);
      verify(dispatch).dispatch("a sunset over water", "auto", "sess6");
    }

    @Test
    @DisplayName("tool_result follow-up streaming: returns SseEmitter")
    void toolResultFollowUpStreaming() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess7");
      when(utils.extractToolResultText(body)).thenReturn("some tool result");

      Object result = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, result);
    }

    @Test
    @DisplayName("tool_result with toolUseId non-null tracks in recentToolUses")
    void toolResultWithToolUseId() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      addWeatherToolUseBlock(body);
      stubWeatherMcpTools();
      ArrayNode messages = (ArrayNode) body.get("messages");
      ObjectNode userMsg = messages.addObject();
      userMsg.put("role", "user");
      ArrayNode content = userMsg.putArray("content");
      ObjectNode toolResultBlock = content.addObject();
      toolResultBlock.put("type", "tool_result");
      toolResultBlock.put("tool_use_id", "toolu_cov123");
      toolResultBlock.put("content", "result data");

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess_tu");
      when(utils.extractToolResultText(body)).thenReturn("result data");

      ObjectNode wrapped = mapper.createObjectNode();
      when(dispatch.dispatch(anyString(), eq("auto"), anyString())).thenReturn("narrated");
      when(adapter.wrapAnthropic(eq("narrated"), eq("auto"))).thenReturn(wrapped);

      Object result = service.handleMessages(body, request);
      assertInstanceOf(ResponseEntity.class, result);
    }

    @Test
    @DisplayName("tool_result dedup: second call within window returns empty SSE")
    void toolResultDedupSuppressesSecondCall() {
      // Build a body where extractToolUseId returns "toolu_dedup99"
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      ArrayNode messages = body.putArray("messages");
      ObjectNode userMsg = messages.addObject();
      userMsg.put("role", "user");
      ArrayNode content = userMsg.putArray("content");
      ObjectNode toolResultBlock = content.addObject();
      toolResultBlock.put("type", "tool_result");
      toolResultBlock.put("tool_use_id", "toolu_dedup99");
      toolResultBlock.put("content", "some result");

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess_dedup_tr");
      when(utils.extractToolResultText(body)).thenReturn("some result");
      when(localConfig.getDefaultModelTimeoutMs()).thenReturn(5000L);

      // First call: registers tool result in dedup map
      Object first = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, first);

      // Second call within dedup window: should return empty SSE (not call dispatch again)
      Object second = service.handleMessages(body, request);
      assertInstanceOf(SseEmitter.class, second);
      // dispatch should have been called only once (dedup suppresses the 2nd)
      verify(dispatch, never()).dispatch(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("tool_result with originalQuestion applies prefix stripping")
    void toolResultWithOriginalQuestion() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      addWeatherToolUseBlock(body);
      stubWeatherMcpTools();
      // Add a user message with a question so extractMostRecentUserQuestion returns it
      ArrayNode messages = (ArrayNode) body.get("messages");
      ObjectNode userMsg = messages.addObject();
      userMsg.put("role", "user");
      userMsg.put("content", "Use get_weather_forecast: what is the weather?");

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess_oq");
      when(utils.extractToolResultText(body)).thenReturn("weather data");
      when(utils.extractSlashCommandArgs("Use get_weather_forecast: what is the weather?"))
          .thenReturn(null);
      when(utils.stripSystemReminders("Use get_weather_forecast: what is the weather?"))
          .thenReturn("Use get_weather_forecast: what is the weather?");

      ObjectNode wrapped = mapper.createObjectNode();
      when(dispatch.dispatch(anyString(), eq("auto"), anyString())).thenReturn("narrated");
      when(adapter.wrapAnthropic(eq("narrated"), eq("auto"))).thenReturn(wrapped);

      Object result = service.handleMessages(body, request);
      assertAll(
          () -> assertInstanceOf(ResponseEntity.class, result),
          () -> verify(dispatch).dispatch(anyString(), eq("auto"), anyString()));
    }
  }

  // ── SSE emit methods via reflection ──────────────────────────────────────

  @Nested
  @DisplayName("emitEmptyMessage")
  class EmitEmptyMessage {

    @Test
    @DisplayName("emits message_start and message_delta events without throwing")
    void doesNotThrow() throws Exception {
      SseEmitter emitter = new SseEmitter(5000L);
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "emitEmptyMessage", String.class, String.class, SseEmitter.class);
      m.setAccessible(true);
      assertDoesNotThrow(() -> m.invoke(service, "msg_test", "auto", emitter));
    }
  }

  @Nested
  @DisplayName("streamOllamaToAnthropicSse")
  class StreamOllamaToAnthropicSse {

    @Test
    @DisplayName("no tool match: calls ollamaStream and invokes chunk handler")
    @SuppressWarnings("unchecked")
    void noToolMatchStreamsOllama() throws Exception {
      when(dispatch.findMcpTool("hello")).thenReturn(null);

      // Capture the chunk handler and invoke it so the lambda body is covered
      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(eq("hello"), captor.capture()))
          .thenAnswer(
              inv -> {
                com.lantz.protocol.utils.ProtocolUtils.ChunkHandler handler = captor.getValue();
                handler.handle("chunk1", false);
                handler.handle("", false);
                handler.handle("done", true);
                return 5;
              });

      SseEmitter emitter = new SseEmitter(5000L);
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "streamOllamaToAnthropicSse",
              String.class,
              String.class,
              String.class,
              String.class,
              SseEmitter.class);
      m.setAccessible(true);
      assertAll(
          () ->
              assertDoesNotThrow(() -> m.invoke(service, "hello", null, "auto", "sess1", emitter)),
          () -> verify(protocolUtils).ollamaStream(eq("hello"), any()));
    }

    @Test
    @DisplayName("with slash tool: emits tool_use SSE")
    void withSlashToolEmitsToolUse() throws Exception {
      SseEmitter emitter = new SseEmitter(5000L);
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "streamOllamaToAnthropicSse",
              String.class,
              String.class,
              String.class,
              String.class,
              SseEmitter.class);
      m.setAccessible(true);
      assertDoesNotThrow(
          () -> m.invoke(service, "a sunset", "generate_image", "auto", "sess2", emitter));
    }

    @Test
    @DisplayName("tool detected in prompt: emits tool_use SSE")
    void toolDetectedEmitsToolUse() throws Exception {
      when(dispatch.findMcpTool("generate an image")).thenReturn("generate_image");

      SseEmitter emitter = new SseEmitter(5000L);
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "streamOllamaToAnthropicSse",
              String.class,
              String.class,
              String.class,
              String.class,
              SseEmitter.class);
      m.setAccessible(true);
      assertDoesNotThrow(
          () -> m.invoke(service, "generate an image", null, "auto", "sess3", emitter));
    }

    @Test
    @DisplayName("dedup: second call within window replays same tool_use id")
    void dedupReplaysSameToolId() throws Exception {
      when(dispatch.findMcpTool("make an image")).thenReturn("generate_image");

      Method m =
          AnthropicService.class.getDeclaredMethod(
              "streamOllamaToAnthropicSse",
              String.class,
              String.class,
              String.class,
              String.class,
              SseEmitter.class);
      m.setAccessible(true);

      SseEmitter emitter1 = new SseEmitter(5000L);
      // First call: registers the tool use in recentToolUses
      m.invoke(service, "make an image", null, "auto", "sess_dedup2", emitter1);

      // Second call within the dedup window: should replay the same toolId
      SseEmitter emitter2 = new SseEmitter(5000L);
      m.invoke(service, "make an image", null, "auto", "sess_dedup2", emitter2);

      // Both calls should have resulted in tool_use emission (not ollama streaming)
      verify(dispatch, times(2)).findMcpTool("make an image");
    }
  }

  // ── Private static method tests via reflection ───────────────────────────

  @Nested
  @DisplayName("extractToolUseId")
  class ExtractToolUseId {

    private Object invoke(ObjectNode body) throws Exception {
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "extractToolUseId", com.fasterxml.jackson.databind.JsonNode.class);
      m.setAccessible(true);
      return m.invoke(null, body);
    }

    @Test
    @DisplayName("returns null when no messages array")
    void noMessages() throws Exception {
      assertNull(invoke(mapper.createObjectNode()));
    }

    @Test
    @DisplayName("returns null when messages array is empty")
    void emptyMessages() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.putArray("messages");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("returns tool_use_id from last message")
    void findsToolUseId() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      ObjectNode block = content.addObject();
      block.put("type", "tool_result");
      block.put("tool_use_id", "toolu_abc123");
      assertEquals("toolu_abc123", invoke(body));
    }

    @Test
    @DisplayName("returns null when tool_result block has blank id")
    void blankToolUseId() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      ObjectNode block = content.addObject();
      block.put("type", "tool_result");
      block.put("tool_use_id", "");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("returns null when content is not array")
    void contentNotArray() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      msg.put("content", "plain text");
      assertNull(invoke(body));
    }
  }

  @Nested
  @DisplayName("buildNarrationPrompt")
  class BuildNarrationPrompt {

    private String invoke(String question, String toolResult) throws Exception {
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "buildNarrationPrompt", String.class, String.class);
      m.setAccessible(true);
      return (String) m.invoke(null, question, toolResult);
    }

    @Test
    @DisplayName("includes question line when question is present")
    void withQuestion() throws Exception {
      String result = invoke("What is the temperature?", "temp data");
      assertAll(
          () -> assertTrue(result.contains("The user asked: What is the temperature?")),
          () -> assertTrue(result.contains("temp data")));
    }

    @Test
    @DisplayName("omits question line when question is null")
    void nullQuestion() throws Exception {
      String result = invoke(null, "some data");
      assertAll(
          () -> assertFalse(result.contains("The user asked:")),
          () -> assertTrue(result.contains("some data")));
    }

    @Test
    @DisplayName("strips leading slash command from question")
    void stripsSlashCommand() throws Exception {
      String result = invoke("/mcp__cluster__generate_image a sunset", "url");
      assertTrue(result.contains("The user asked: a sunset"));
    }

    @Test
    @DisplayName("prepends 'What is the weather in' when weather result and no weather context")
    void prefixesWeatherQuestion() throws Exception {
      String result = invoke("New York", "# Weather for New York\nsome data");
      assertTrue(result.contains("The user asked: What is the weather in New York?"));
    }

    @Test
    @DisplayName(
        "weather question with weather keyword — does NOT prepend 'What is the weather in'")
    void weatherKeywordKeepsOriginal() throws Exception {
      String result = invoke("weather in Tampa?", "# Weather for Tampa\nsome data");
      assertAll(
          () -> assertTrue(result.contains("The user asked: weather in Tampa?")),
          () -> assertFalse(result.contains("What is the weather in weather in Tampa?")));
    }

    @Test
    @DisplayName("mcp prefix that consumes entire question → question becomes null")
    void mcpPrefixConsumesEntireQuestion() throws Exception {
      // Regex requires trailing whitespace after tool name; trailing space leaves "" after strip
      String result = invoke("mcp__cluster__generate_image ", "tool result data");
      assertFalse(
          result.contains("The user asked:"),
          "Empty-after-strip question should produce no question line");
    }

    @Test
    @DisplayName("null toolResult: skips weather wrapping even when question has weather keyword")
    void nullToolResultSkipsWeatherWrap() throws Exception {
      // toolResult is null → condition skips weather context check
      String result = invoke("Tampa", null);
      // Should still include question, but no weather wrapping since toolResult is null
      assertTrue(result.contains("The user asked: Tampa"));
    }

    // Each keyword below short-circuits a distinct arm of the hasWeatherContext OR-chain
    // (lines 604–610). A question already containing the keyword must NOT be wrapped with the
    // "What is the weather in ..." prefix, proving that arm evaluated true.
    @Test
    @DisplayName("'forecast' keyword suppresses the weather-prefix wrapping")
    void forecastKeyword() throws Exception {
      String result = invoke("forecast for Tampa", "# Weather for Tampa\ndata");
      assertAll(
          () -> assertTrue(result.contains("The user asked: forecast for Tampa")),
          () -> assertFalse(result.contains("What is the weather in forecast")));
    }

    @Test
    @DisplayName("'temperature' keyword suppresses the weather-prefix wrapping")
    void temperatureKeyword() throws Exception {
      String result = invoke("temperature in Tampa", "# Weather for Tampa\ndata");
      assertFalse(result.contains("What is the weather in temperature"));
    }

    @Test
    @DisplayName("'rain' keyword suppresses the weather-prefix wrapping")
    void rainKeyword() throws Exception {
      String result = invoke("will it rain in Tampa", "# Weather for Tampa\ndata");
      assertFalse(result.contains("What is the weather in will it rain"));
    }

    @Test
    @DisplayName("'snow' keyword suppresses the weather-prefix wrapping")
    void snowKeyword() throws Exception {
      String result = invoke("snow in Denver", "# Weather for Denver\ndata");
      assertFalse(result.contains("What is the weather in snow"));
    }

    @Test
    @DisplayName("'wind' keyword suppresses the weather-prefix wrapping")
    void windKeyword() throws Exception {
      String result = invoke("wind in Chicago", "# Weather for Chicago\ndata");
      assertFalse(result.contains("What is the weather in wind"));
    }

    @Test
    @DisplayName("'humid' keyword suppresses the weather-prefix wrapping")
    void humidKeyword() throws Exception {
      String result = invoke("how humid is Tampa", "# Weather for Tampa\ndata");
      assertFalse(result.contains("What is the weather in how humid"));
    }

    @Test
    @DisplayName("'climate' keyword suppresses the weather-prefix wrapping")
    void climateKeyword() throws Exception {
      String result = invoke("climate of Tampa", "# Weather for Tampa\ndata");
      assertFalse(result.contains("What is the weather in climate"));
    }
  }

  // ── extractCalledToolName ─────────────────────────────────────────────────

  @Nested
  @DisplayName("extractCalledToolName")
  class ExtractCalledToolName {

    private String invoke(ObjectNode body) throws Exception {
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "extractCalledToolName", com.fasterxml.jackson.databind.JsonNode.class);
      m.setAccessible(true);
      return (String) m.invoke(null, body);
    }

    @Test
    @DisplayName("returns null when messages is not an array")
    void messagesNotArray() throws Exception {
      assertNull(invoke(mapper.createObjectNode()));
    }

    @Test
    @DisplayName("skips messages whose role is not assistant")
    void skipsNonAssistant() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      msg.putArray("content").addObject().put("type", "tool_use").put("name", "mcp__c__foo");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("skips assistant message whose content is not an array")
    void assistantContentNotArray() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "assistant");
      msg.put("content", "plain text reply");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("tool name without '__' separator is returned verbatim (sep < 0 branch)")
    void noSeparatorReturnsVerbatim() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "assistant");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "tool_use").put("name", "barefoo");
      // name has no "__" → lastIndexOf returns -1 → returns the whole name unchanged.
      assertEquals("barefoo", invoke(body));
    }

    @Test
    @DisplayName("qualified tool name with '__' returns the bare suffix")
    void qualifiedNameReturnsSuffix() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "assistant");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "tool_use").put("name", "mcp__cluster__generate_image");
      assertEquals("generate_image", invoke(body));
    }
  }

  @Nested
  @DisplayName("streamNarration")
  class StreamNarration {

    @Test
    @DisplayName("invokes ollamaStream with chunk handler and emits SSE events")
    void streamNarrationInvokesChunkHandler() throws Exception {
      org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter =
          new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(5000L);

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(eq("Narrate this."), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("narrated text", false);
                captor.getValue().handle("", false);
                return 7;
              });

      java.lang.reflect.Method m =
          AnthropicService.class.getDeclaredMethod(
              "streamNarration",
              String.class,
              String.class,
              org.springframework.web.servlet.mvc.method.annotation.SseEmitter.class);
      m.setAccessible(true);
      assertAll(
          () -> assertDoesNotThrow(() -> m.invoke(service, "Narrate this.", "auto", emitter)),
          () -> verify(protocolUtils).ollamaStream(eq("Narrate this."), any()));
    }

    @Test
    @DisplayName("tool_result streaming executes lambda that calls streamNarration")
    void toolResultStreamingLambdaExecutes() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      addWeatherToolUseBlock(body);
      stubWeatherMcpTools();

      when(adapter.extractModel(body)).thenReturn("auto");
      when(request.getHeader("x-api-key")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess_ssr");
      when(utils.extractToolResultText(body)).thenReturn("weather: 72F sunny");
      when(localConfig.getDefaultModelTimeoutMs()).thenReturn(5000L);

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(anyString(), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("nice weather", false);
                return 4;
              });

      service.handleMessages(body, request);

      verify(protocolUtils, timeout(1000)).ollamaStream(anyString(), any());
    }
  }

  @Nested
  @DisplayName("extractMostRecentUserQuestion")
  class ExtractMostRecentUserQuestion {

    private String invoke(ObjectNode body) throws Exception {
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "extractMostRecentUserQuestion", com.fasterxml.jackson.databind.JsonNode.class);
      m.setAccessible(true);
      return (String) m.invoke(service, body);
    }

    @Test
    @DisplayName("returns null when messages is not array")
    void notArray() throws Exception {
      assertNull(invoke(mapper.createObjectNode()));
    }

    @Test
    @DisplayName("extracts text content from last user message")
    void textContent() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      msg.put("content", "tell me about weather");
      when(utils.extractSlashCommandArgs("tell me about weather")).thenReturn(null);
      when(utils.stripSystemReminders("tell me about weather")).thenReturn("tell me about weather");
      assertEquals("tell me about weather", invoke(body));
    }

    @Test
    @DisplayName("skips non-user messages")
    void skipsNonUser() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode assistant = msgs.addObject();
      assistant.put("role", "assistant");
      assistant.put("content", "I can help");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("skips all-tool-result content blocks")
    void skipsAllToolResults() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "tool_result").put("content", "data");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("extracts text block from mixed content array")
    void mixedContentArray() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "text").put("text", "my question");
      when(utils.extractSlashCommandArgs("my question")).thenReturn(null);
      when(utils.stripSystemReminders("my question")).thenReturn("my question");
      assertEquals("my question", invoke(body));
    }

    @Test
    @DisplayName("returns slash command args from text block in array content")
    void slashCommandArgsFromArrayBlock() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "text").put("text", "/generate image of a cat");
      when(utils.extractSlashCommandArgs("/generate image of a cat")).thenReturn("image of a cat");
      assertEquals("image of a cat", invoke(body));
    }

    @Test
    @DisplayName("returns slash command args from textual content")
    void slashCommandArgsFromTextual() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      msg.put("content", "/review this code");
      when(utils.extractSlashCommandArgs("/review this code")).thenReturn("this code");
      assertEquals("this code", invoke(body));
    }

    @Test
    @DisplayName("returns null when stripped content is blank")
    void strippedIsBlank() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      msg.put("content", "   ");
      when(utils.extractSlashCommandArgs("   ")).thenReturn(null);
      when(utils.stripSystemReminders("   ")).thenReturn("   ");
      assertNull(invoke(body));
    }

    @Test
    @DisplayName("mixed array with non-text block type: skips non-text blocks")
    void mixedArrayWithNonTextBlock() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      // Non-tool_result (so allToolResults=false), non-text type block → skipped
      content.addObject().put("type", "image_url").put("url", "http://example.com/img.png");
      assertNull(invoke(body)); // no text block found → returns null
    }

    @Test
    @DisplayName("mixed array with blank text block: skips blank text, returns null")
    void mixedArrayWithBlankTextBlock() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content
          .addObject()
          .put("type", "text")
          .put("text", "   "); // blank text — skips the !isBlank check
      assertNull(invoke(body)); // blank text → !isBlank=false → skipped → returns null
    }

    @Test
    @DisplayName("mixed array with text block stripped to blank: continues to next message")
    void mixedArrayTextBlockStrippedToBlank() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "text").put("text", "some text");
      when(utils.extractSlashCommandArgs("some text")).thenReturn(null);
      when(utils.stripSystemReminders("some text")).thenReturn(""); // stripped to blank
      assertNull(invoke(body)); // stripped is blank → continues → no more messages → null
    }
  }

  // ── extractToolUseId edge cases ───────────────────────────────────────────

  @Nested
  @DisplayName("extractToolUseId extra")
  class ExtractToolUseIdExtra {

    private String invoke(ObjectNode body) throws Exception {
      Method m =
          AnthropicService.class.getDeclaredMethod(
              "extractToolUseId", com.fasterxml.jackson.databind.JsonNode.class);
      m.setAccessible(true);
      return (String) m.invoke(null, body);
    }

    @Test
    @DisplayName("returns null when array content has no tool_result block")
    void noToolResultInArray() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode msgs = body.putArray("messages");
      ObjectNode msg = msgs.addObject();
      msg.put("role", "user");
      ArrayNode content = msg.putArray("content");
      content.addObject().put("type", "text").put("text", "some question");
      assertNull(invoke(body)); // array content but no tool_result block → L413 return null
    }
  }

  // ── handleListModels ──────────────────────────────────────────────────────

  @Nested
  @DisplayName("handleListModels")
  class HandleListModels {

    @Test
    @DisplayName("non-empty catalogue: prefixes ids with claude- and sets first/last id")
    void nonEmptyCatalogue() {
      when(localConfig.getModelsList())
          .thenReturn(new String[][] {{"auto", "fast"}, {"coder", "code"}});
      ResponseEntity<ObjectNode> result = service.handleListModels();
      ObjectNode b = result.getBody();
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertEquals(2, b.path("data").size()),
          () -> assertEquals("claude-auto", b.path("data").get(0).path("id").asText()),
          () -> assertEquals("auto", b.path("data").get(0).path("display_name").asText()),
          () -> assertFalse(b.path("has_more").asBoolean()),
          () -> assertEquals("claude-auto", b.path("first_id").asText()),
          () -> assertEquals("claude-coder", b.path("last_id").asText()));
    }

    @Test
    @DisplayName("empty catalogue: data is empty and first/last id are null")
    void emptyCatalogue() {
      when(localConfig.getModelsList()).thenReturn(new String[][] {});
      ResponseEntity<ObjectNode> result = service.handleListModels();
      ObjectNode b = result.getBody();
      assertAll(
          () -> assertEquals(0, b.path("data").size()),
          () -> assertTrue(b.path("first_id").isNull()),
          () -> assertTrue(b.path("last_id").isNull()));
    }
  }

  // ── stripClaudePrefix ─────────────────────────────────────────────────────

  @Nested
  @DisplayName("stripClaudePrefix")
  class StripClaudePrefix {

    @Test
    @DisplayName("null model is returned unchanged")
    void nullModel() {
      assertNull(AnthropicService.stripClaudePrefix(null));
    }

    @Test
    @DisplayName("model without claude- prefix is returned unchanged")
    void noPrefix() {
      assertEquals("auto", AnthropicService.stripClaudePrefix("auto"));
    }

    @Test
    @DisplayName("claude-<alias> strips the prefix for non-real models")
    void stripsPrefixForAlias() {
      assertEquals("planner", AnthropicService.stripClaudePrefix("claude-planner"));
    }

    @Test
    @DisplayName("real Anthropic sonnet model keeps the claude- prefix")
    void keepsSonnet() {
      assertEquals("claude-sonnet-4-6", AnthropicService.stripClaudePrefix("claude-sonnet-4-6"));
    }

    @Test
    @DisplayName("real Anthropic opus model keeps the claude- prefix")
    void keepsOpus() {
      assertEquals("claude-3-opus", AnthropicService.stripClaudePrefix("claude-3-opus"));
    }

    @Test
    @DisplayName("real Anthropic haiku model keeps the claude- prefix")
    void keepsHaiku() {
      assertEquals("claude-3-5-haiku", AnthropicService.stripClaudePrefix("claude-3-5-haiku"));
    }
  }

  // ── display() and sid() null branches ────────────────────────────────────

  @Nested
  @DisplayName("display and sid private helpers")
  class DisplayAndSid {

    @Test
    @DisplayName("display(null) falls back to localConfig.getDefaultModelName()")
    void displayNullFallsBack() throws Exception {
      when(localConfig.getDefaultModelName()).thenReturn("qwen2.5:7b");
      java.lang.reflect.Method m =
          AnthropicService.class.getDeclaredMethod("display", String.class);
      m.setAccessible(true);
      String result = (String) m.invoke(service, (Object) null);
      assertEquals("qwen2.5:7b", result);
    }

    @Test
    @DisplayName("display(blank) falls back to localConfig.getDefaultModelName()")
    void displayBlankFallsBack() throws Exception {
      when(localConfig.getDefaultModelName()).thenReturn("qwen2.5:7b");
      java.lang.reflect.Method m =
          AnthropicService.class.getDeclaredMethod("display", String.class);
      m.setAccessible(true);
      String result = (String) m.invoke(service, "  ");
      assertEquals("qwen2.5:7b", result);
    }

    @Test
    @DisplayName("sid(null) returns a random UUID string")
    void sidNullReturnsUuid() throws Exception {
      java.lang.reflect.Method m = AnthropicService.class.getDeclaredMethod("sid", String.class);
      m.setAccessible(true);
      String result = (String) m.invoke(null, (Object) null);
      assertAll(() -> assertNotNull(result), () -> assertFalse(result.isBlank()));
    }
  }

  @Nested
  @DisplayName("countTokens")
  class CountTokens {

    @Test
    @DisplayName("string system + string content: ~chars/4 input_tokens")
    void stringContentAndSystem() {
      ObjectNode body = mapper.createObjectNode();
      body.put("system", "abcd"); // 4 chars
      body.putArray("messages").addObject().put("role", "user").put("content", "abcdefgh"); // 8
      ResponseEntity<ObjectNode> result = service.countTokens(body);
      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertEquals(3, result.getBody().path("input_tokens").asInt())); // (4+8)/4
    }

    @Test
    @DisplayName("content-block array: sums text blocks and textual elements (no system)")
    void contentBlockArray() {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode content =
          body.putArray("messages").addObject().put("role", "user").putArray("content");
      content.addObject().put("type", "text").put("text", "12345678"); // text block → 8
      content.add("xyz"); // textual array element → 3
      ResponseEntity<ObjectNode> result = service.countTokens(body);
      assertEquals(2, result.getBody().path("input_tokens").asInt()); // (8+3)/4
    }

    @Test
    @DisplayName("empty request floors at 1 input_token")
    void emptyFloorsAtOne() {
      ResponseEntity<ObjectNode> result = service.countTokens(mapper.createObjectNode());
      assertEquals(1, result.getBody().path("input_tokens").asInt());
    }
  }
}
