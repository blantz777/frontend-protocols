package com.lantz.protocol.openai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.protocol.interfaces.DispatchService;
import com.lantz.protocol.interfaces.LocalConfig;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.ProtocolUtils;
import com.lantz.protocol.utils.SessionIdExtractor;
import jakarta.servlet.http.HttpServletRequest;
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
@DisplayName("OpenAiService")
class OpenAiServiceTest {

  // Real default methods, so resolveStreamingCategory falls through to the stubbed
  // resolveSpecialistCategory.
  @Mock(answer = Answers.CALLS_REAL_METHODS)
  private DispatchService dispatch;

  @Mock private FormatAdapter adapter;
  @Mock private SessionIdExtractor sessionIdExtractor;
  @Mock private LocalConfig localConfig;
  @Mock private ProtocolUtils protocolUtils;
  @Mock private HttpServletRequest request;

  private OpenAiService service;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    service = new OpenAiService(dispatch, protocolUtils, localConfig, adapter, sessionIdExtractor);
  }

  @Nested
  @DisplayName("handleListModels")
  class HandleListModels {

    @Test
    @DisplayName("returns 200 with models list from adapter")
    void returnsModelsList() {
      ObjectNode modelsResponse = mapper.createObjectNode();
      modelsResponse.put("object", "list");
      modelsResponse.putArray("data");
      when(adapter.buildModelsList()).thenReturn(modelsResponse);

      ResponseEntity<ObjectNode> result = service.handleListModels();

      assertAll(
          () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
          () -> assertNotNull(result.getBody()),
          () -> assertEquals("list", result.getBody().path("object").asText()));
    }
  }

  @Nested
  @DisplayName("handleChatCompletions non-streaming")
  class HandleChatCompletionsNonStreaming {

    @Test
    @DisplayName("dispatches and wraps response in OpenAI format when stream=false")
    void nonStreamingDispatch() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("hello");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess1");
      when(dispatch.dispatch("hello", "auto", "sess1")).thenReturn("the response");

      ObjectNode wrapped = mapper.createObjectNode();
      wrapped.put("object", "chat.completion");
      when(adapter.wrapOpenAi("the response", "auto")).thenReturn(wrapped);

      Object result = service.handleChatCompletions(body, request);

      @SuppressWarnings("unchecked")
      ResponseEntity<ObjectNode> entity = (ResponseEntity<ObjectNode>) result;
      assertAll(
          () -> assertInstanceOf(ResponseEntity.class, result),
          () -> assertEquals(HttpStatus.OK, entity.getStatusCode()));
    }

    @Test
    @DisplayName("returns raw passthrough response directly when dispatcher handles it")
    void rawMultimodalPassthrough() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);

      when(adapter.extractModel(body)).thenReturn("vision");
      ObjectNode rawResponse = mapper.createObjectNode();
      rawResponse.put("object", "chat.completion");
      rawResponse.put("model", "qwen2.5vl:7b");
      when(dispatch.tryRawMultimodalPassthrough(body, "vision"))
          .thenReturn(java.util.Optional.of((JsonNode) rawResponse));

      Object result = service.handleChatCompletions(body, request);

      @SuppressWarnings("unchecked")
      ResponseEntity<JsonNode> entity = (ResponseEntity<JsonNode>) result;
      assertAll(
          () -> assertInstanceOf(ResponseEntity.class, result),
          () -> assertEquals(HttpStatus.OK, entity.getStatusCode()),
          () -> assertEquals(rawResponse, entity.getBody()));
      verify(adapter, never()).extractPrompt(any(), any());
    }

    @Test
    @DisplayName("returns SseEmitter when stream=true with no specialist category")
    void streamingFastPath() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("hello");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("auto")).thenReturn(null);

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(SseEmitter.class, result);
    }

    @Test
    @DisplayName("stream=true, fast route, tool match: goes through dispatch so the tool runs")
    void streamingFastToolMatchRoutesThroughDispatch() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      String prompt = "What's the weather forecast for Boston, MA this week?";

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn(prompt);
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-wx");
      when(dispatch.resolveStreamingCategory("auto", prompt, "sess-wx")).thenReturn(null);
      when(dispatch.findMcpTool(prompt)).thenReturn("get_weather_forecast");
      when(dispatch.routeByCategory("fast", "sess-wx", prompt)).thenReturn("Sunny all week.");

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch, timeout(1000)).routeByCategory("fast", "sess-wx", prompt);
      verify(protocolUtils, never())
          .ollamaStream(anyString(), any(ProtocolUtils.ChunkHandler.class));
    }

    @Test
    @DisplayName("returns SseEmitter when stream=true with specialist category")
    void streamingSpecialistPath() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("write code");
      when(adapter.extractModel(body)).thenReturn("coder");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess2");
      when(dispatch.resolveSpecialistCategory("coder")).thenReturn("code");
      when(dispatch.routeByCategory(eq("code"), anyString(), eq("write code")))
          .thenReturn("code output");

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch, timeout(1000)).routeByCategory(eq("code"), anyString(), eq("write code"));
    }

    @Test
    @DisplayName("streaming auto: classified with the prompt, a specialist result routes to it")
    void streamingAutoClassifiedToSpecialist() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("What is IDIC?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-auto");
      when(dispatch.resolveStreamingCategory("auto", "What is IDIC?", "sess-auto"))
          .thenReturn("rag");
      when(dispatch.routeByCategory(eq("rag"), anyString(), eq("What is IDIC?")))
          .thenReturn("Infinite Diversity in Infinite Combinations");

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch, timeout(1000)).routeByCategory(eq("rag"), anyString(), eq("What is IDIC?"));
    }

    @Test
    @DisplayName("streaming specialist: every streamed piece is handed to the SSE writer")
    void streamingSpecialistForwardsEachPiece() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("What is IDIC?");
      when(adapter.extractModel(body)).thenReturn("rag");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-pieces");
      when(dispatch.resolveSpecialistCategory("rag")).thenReturn("rag");
      java.util.List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
      java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
      doAnswer(
              inv -> {
                java.util.function.Consumer<String> emit = inv.getArgument(3);
                for (String piece : new String[] {"Infinite ", "", null, "Diversity"}) {
                  emit.accept(piece);
                  seen.add(String.valueOf(piece));
                }
                done.countDown();
                return null;
              })
          .when(dispatch)
          .streamByCategory(eq("rag"), eq("sess-pieces"), eq("What is IDIC?"), any());

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(SseEmitter.class, result);
      assertDoesNotThrow(() -> assertTrue(done.await(1, java.util.concurrent.TimeUnit.SECONDS)));
      assertEquals(java.util.List.of("Infinite ", "", "null", "Diversity"), seen);
    }

    @Test
    @DisplayName("specialist SSE lambda executes writeOpenAiSse without error")
    void streamingSpecialistLambdaExecutes() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("plan this");
      when(adapter.extractModel(body)).thenReturn("planner");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess3");
      when(dispatch.resolveSpecialistCategory("planner")).thenReturn("plan");
      when(dispatch.routeByCategory(eq("plan"), anyString(), eq("plan this")))
          .thenReturn("the plan");
      when(localConfig.getDefaultModelTimeoutMs()).thenReturn(5000L);

      SseEmitter result = (SseEmitter) service.handleChatCompletions(body, request);

      java.util.concurrent.TimeUnit.MILLISECONDS.sleep(200);
      assertNotNull(result);
    }

    @Test
    @DisplayName("fast SSE lambda executes streamOllamaToOpenAiSse with chunk handler")
    void streamingFastLambdaExecutes() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("hello");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("auto")).thenReturn(null);
      when(localConfig.getDefaultModelTimeoutMs()).thenReturn(5000L);
      // model="auto" is non-blank so display() returns "auto" without calling getDefaultModelName()

      org.mockito.ArgumentCaptor<com.lantz.protocol.utils.ProtocolUtils.ChunkHandler> captor =
          org.mockito.ArgumentCaptor.forClass(
              com.lantz.protocol.utils.ProtocolUtils.ChunkHandler.class);
      when(protocolUtils.ollamaStream(
              any(com.fasterxml.jackson.databind.node.ArrayNode.class), captor.capture()))
          .thenAnswer(
              inv -> {
                captor.getValue().handle("token", false);
                captor.getValue().handle("", false);
                captor.getValue().handle("", true); // done=true branch
                return 2;
              });

      SseEmitter result = (SseEmitter) service.handleChatCompletions(body, request);

      org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.node.ArrayNode> sent =
          org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.node.ArrayNode.class);
      verify(protocolUtils, timeout(1000))
          .ollamaStream(sent.capture(), any(ProtocolUtils.ChunkHandler.class));
      assertAll(
          () -> assertNotNull(result),
          () -> assertEquals(2, sent.getValue().size()),
          () -> assertEquals("system", sent.getValue().get(0).path("role").asText()),
          () -> assertEquals("hello", sent.getValue().get(1).path("content").asText()));
    }

    @Test
    @DisplayName("fast stream sends the earlier turns the client sent, then the current prompt")
    void streamingFastSendsConversationHistory() throws Exception {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "system").put("content", "client system prompt");
      messages.addObject().put("role", "user").put("content", "How does Baeldung describe JPA?");
      messages
          .addObject()
          .put("role", "assistant")
          .put("content", "Through its course Learn Spring Data JPA.");
      messages.addObject().put("role", "assistant").put("content", "  ");
      messages.addObject().put("role", "tool").put("content", "tool output");
      com.fasterxml.jackson.databind.node.ArrayNode parts =
          messages.addObject().put("role", "user").putArray("content");
      parts.addObject().put("type", "text").put("text", "What is this");
      parts.addObject().put("type", "image_url").putObject("image_url").put("url", "data:x");
      parts.addObject().put("type", "text").put("text", "picture?");
      messages.addObject().put("role", "assistant").put("content", "A diagram.");
      messages.addObject().put("role", "user").put("content", "Summarize that course");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("Summarize that course");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(localConfig.getSystemMessage()).thenReturn("router system");
      when(localConfig.getDefaultModelTimeoutMs()).thenReturn(5000L);

      service.handleChatCompletions(body, request);

      org.mockito.ArgumentCaptor<com.fasterxml.jackson.databind.node.ArrayNode> sent =
          org.mockito.ArgumentCaptor.forClass(com.fasterxml.jackson.databind.node.ArrayNode.class);
      verify(protocolUtils, timeout(1000))
          .ollamaStream(sent.capture(), any(ProtocolUtils.ChunkHandler.class));
      com.fasterxml.jackson.databind.node.ArrayNode m = sent.getValue();
      assertAll(
          () -> assertEquals(6, m.size()),
          () -> assertEquals("Summarize that course", m.get(5).path("content").asText()),
          () -> assertEquals("router system", m.get(0).path("content").asText()),
          () -> assertEquals("How does Baeldung describe JPA?", m.get(1).path("content").asText()),
          () -> assertEquals("assistant", m.get(2).path("role").asText()),
          () -> assertEquals("What is this\npicture?", m.get(3).path("content").asText()),
          () -> assertEquals("A diagram.", m.get(4).path("content").asText()),
          () -> assertFalse(m.toString().contains("client system prompt")),
          () -> assertFalse(m.toString().contains("tool output")));
      verify(sessionIdExtractor).fromConversation(request, "How does Baeldung describe JPA?");
    }

    @Test
    @DisplayName("no session from the client: one derived from the conversation is used")
    void derivedSessionUsedForSpecialistRoute() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      body.putArray("messages").addObject().put("role", "user").put("content", "What is IDIC?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("What is IDIC?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(sessionIdExtractor.fromConversation(request, "What is IDIC?"))
          .thenReturn("openai:abc123");
      when(dispatch.dispatch("What is IDIC?", "auto", "openai:abc123")).thenReturn("answer");
      when(adapter.wrapOpenAi("answer", "auto")).thenReturn(mapper.createObjectNode());

      service.handleChatCompletions(body, request);

      verify(dispatch).dispatch("What is IDIC?", "auto", "openai:abc123");
    }

    @Test
    @DisplayName("earlier turns are handed to dispatch, and routing gets the session")
    void clientHistoryHandedToDispatch() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "What does IDIC stand for?");
      messages.addObject().put("role", "assistant").put("content", "Infinite Diversity.");
      messages.addObject().put("role", "user").put("content", "What does its symbol look like?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("What does its symbol look like?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(sessionIdExtractor.fromConversation(request, "What does IDIC stand for?"))
          .thenReturn("openai:idic");
      when(dispatch.resolveStreamingCategory(
              "auto", "What does its symbol look like?", "openai:idic"))
          .thenReturn("rag");

      service.handleChatCompletions(body, request);

      verify(dispatch)
          .useClientHistory(
              "openai:idic",
              java.util.List.of(
                  new com.lantz.protocol.interfaces.ChatTurn("user", "What does IDIC stand for?"),
                  new com.lantz.protocol.interfaces.ChatTurn("assistant", "Infinite Diversity.")));
      verify(dispatch, timeout(1000))
          .streamByCategory(
              eq("rag"), eq("openai:idic"), eq("What does its symbol look like?"), any());
    }

    @Test
    @DisplayName("first turn (no earlier turns) hands over no history")
    void noHistoryNotHandedOver() {
      ObjectNode body = mapper.createObjectNode();
      body.putArray("messages").addObject().put("role", "user").put("content", "hello there");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("hello there");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("react:y");
      when(dispatch.dispatch("hello there", "auto", "react:y")).thenReturn("hi");
      when(adapter.wrapOpenAi("hi", "auto")).thenReturn(mapper.createObjectNode());

      service.handleChatCompletions(body, request);

      verify(dispatch, never()).useClientHistory(any(), any());
    }

    @Test
    @DisplayName("first turn with a derived session hands over an empty history (clears it)")
    void derivedFirstTurnClearsSession() {
      ObjectNode body = mapper.createObjectNode();
      body.putArray("messages").addObject().put("role", "user").put("content", "What is IDIC?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("What is IDIC?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(sessionIdExtractor.fromConversation(request, "What is IDIC?")).thenReturn("openai:x");
      when(dispatch.dispatch("What is IDIC?", "auto", "openai:x")).thenReturn("answer");
      when(adapter.wrapOpenAi("answer", "auto")).thenReturn(mapper.createObjectNode());

      service.handleChatCompletions(body, request);

      verify(dispatch).useClientHistory("openai:x", java.util.List.of());
    }

    @Test
    @DisplayName("a session the client sent wins; nothing is derived")
    void clientSessionNotReplaced() {
      ObjectNode body = mapper.createObjectNode();
      body.putArray("messages").addObject().put("role", "user").put("content", "hi there");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("hi there");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("react:x");
      when(dispatch.dispatch("hi there", "auto", "react:x")).thenReturn("hello");
      when(adapter.wrapOpenAi("hello", "auto")).thenReturn(mapper.createObjectNode());

      service.handleChatCompletions(body, request);

      verify(sessionIdExtractor, never()).fromConversation(any(), any());
    }
  }

  // ── display() and sid() null branches ─────────────────────────────────────

  @Nested
  @DisplayName("display and sid private helpers")
  class DisplayAndSid {

    @Test
    @DisplayName("display(null) falls back to localConfig.getDefaultModelName()")
    void displayNullFallsBack() throws Exception {
      when(localConfig.getDefaultModelName()).thenReturn("qwen2.5:7b");
      java.lang.reflect.Method m = OpenAiService.class.getDeclaredMethod("display", String.class);
      m.setAccessible(true);
      String result = (String) m.invoke(service, (Object) null);
      assertEquals("qwen2.5:7b", result);
    }

    @Test
    @DisplayName("display(blank) falls back to localConfig.getDefaultModelName()")
    void displayBlankFallsBack() throws Exception {
      when(localConfig.getDefaultModelName()).thenReturn("qwen2.5:7b");
      java.lang.reflect.Method m = OpenAiService.class.getDeclaredMethod("display", String.class);
      m.setAccessible(true);
      String result = (String) m.invoke(service, "  ");
      assertEquals("qwen2.5:7b", result);
    }

    @Test
    @DisplayName("sid(null) returns a random UUID string")
    void sidNullReturnsUuid() throws Exception {
      java.lang.reflect.Method m = OpenAiService.class.getDeclaredMethod("sid", String.class);
      m.setAccessible(true);
      String result = (String) m.invoke(null, (Object) null);
      assertAll(() -> assertNotNull(result), () -> assertFalse(result.isBlank()));
    }

    @Test
    @DisplayName("emitChunk with null content omits the content field from the delta")
    void emitChunkNullContentOmitsField() throws Exception {
      // Every production caller passes a non-null content string, so the `content != null` false
      // branch is only reachable directly. Driving it with null verifies the delta is emitted
      // without a "content" key (only the role survives).
      java.util.List<String> sent = new java.util.ArrayList<>();
      SseEmitter emitter =
          new SseEmitter(5000L) {
            @Override
            public void send(SseEmitter.SseEventBuilder builder) throws java.io.IOException {
              builder
                  .build()
                  .forEach(
                      d -> {
                        if (d.getData() != null) sent.add(d.getData().toString());
                      });
            }
          };
      java.lang.reflect.Method m =
          OpenAiService.class.getDeclaredMethod(
              "emitChunk",
              SseEmitter.class,
              String.class,
              String.class,
              long.class,
              String.class,
              String.class,
              String.class);
      m.setAccessible(true);
      // role="assistant", content=null, finishReason=null
      m.invoke(service, emitter, "id1", "model1", 123L, "assistant", null, null);

      String payload = String.join("", sent);
      assertAll(
          () -> assertTrue(payload.contains("\"role\":\"assistant\""), "role present"),
          () -> assertFalse(payload.contains("\"content\""), "content field omitted when null"));
    }
  }

  @Nested
  @DisplayName("context-aware tool detection from message history")
  class ContextAwareToolDetection {

    @Test
    @DisplayName(
        "follow-up prompt triggers tool when prior user message matches on combined string")
    void followUpPromptUsesContextToFindTool() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "what is the weather in miami?");
      messages.addObject().put("role", "assistant").put("content", "Miami is 85°F and sunny.");
      messages.addObject().put("role", "user").put("content", "what about in Tampa?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("what about in Tampa?");
      when(adapter.extractModel(body)).thenReturn("brainiac");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn(null);
      when(dispatch.resolveSpecialistCategory("brainiac")).thenReturn("brainiac");
      // bare prompt doesn't match
      when(dispatch.findMcpTool("what about in Tampa?")).thenReturn(null);
      // combined string (prior first, current second) matches
      String combined = "what is the weather in miami?\nwhat about in Tampa?";
      when(dispatch.findMcpTool(combined)).thenReturn("get_weather_forecast");
      when(dispatch.routeByCategory(eq("brainiac"), anyString(), eq(combined)))
          .thenReturn("Tampa is 80°F and sunny.");

      ObjectNode wrapped = mapper.createObjectNode().put("object", "chat.completion");
      lenient().when(adapter.wrapOpenAi(any(), any())).thenReturn(wrapped);

      Object result = service.handleChatCompletions(body, request);
      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch, timeout(1000)).routeByCategory(eq("brainiac"), anyString(), eq(combined));
    }

    @Test
    @DisplayName("bare prompt with tool match uses prompt directly — no context lookup")
    void barePromptToolMatchSkipsContextLookup() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", true);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "what is the weather in miami?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("what is the weather in miami?");
      when(adapter.extractModel(body)).thenReturn("brainiac");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-w");
      when(dispatch.findMcpTool("what is the weather in miami?"))
          .thenReturn("get_weather_forecast");
      when(dispatch.resolveSpecialistCategory("brainiac")).thenReturn("brainiac");
      when(dispatch.routeByCategory(
              eq("brainiac"), anyString(), eq("what is the weather in miami?")))
          .thenReturn("Miami is 85°F.");

      Object result = service.handleChatCompletions(body, request);
      assertInstanceOf(SseEmitter.class, result);
      verify(dispatch, timeout(1000))
          .routeByCategory(eq("brainiac"), anyString(), eq("what is the weather in miami?"));
    }

    @Test
    @DisplayName("no prior message — falls back to bare prompt dispatch")
    void noPriorMessageFallsBackToBarePrompt() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("what about now?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-np");
      when(dispatch.findMcpTool("what about now?")).thenReturn(null);
      when(dispatch.dispatch("what about now?", "auto", "sess-np")).thenReturn("some answer");
      when(adapter.wrapOpenAi("some answer", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);
      assertInstanceOf(ResponseEntity.class, result);
    }

    @Test
    @DisplayName("extractPriorUserMessage — skips blank prior content, returns null")
    void extractPriorUserMessageSkipsBlank() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "");
      messages.addObject().put("role", "user").put("content", "what about now?");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("what about now?");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-blank");
      when(dispatch.findMcpTool("what about now?")).thenReturn(null);
      when(dispatch.dispatch("what about now?", "auto", "sess-blank")).thenReturn("ok");
      when(adapter.wrapOpenAi("ok", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);
      assertInstanceOf(ResponseEntity.class, result);
    }
  }

  @Nested
  @DisplayName("previous-image edit follow-up detection")
  class PreviousImageEditDetection {

    @Test
    @DisplayName("detects a previous-image edit follow-up and force-routes with the edit marker")
    void detectsPreviousImageEditFollowUp() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "user").put("content", "draw a cat");
      messages
          .addObject()
          .put("role", "assistant")
          .put(
              "content",
              "![Generated image](http://host/images/a.png)\n\nDownload: http://host/images/a.png");
      messages
          .addObject()
          .put("role", "user")
          .put("content", "that image is close, but instead make it blue");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("that image is close, but instead make it blue");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-edit");
      String expectedPrompt =
          "[[EDIT_IMAGE_URL:http://host/images/a.png]] that image is close, but instead make it"
              + " blue";
      when(dispatch.dispatch(expectedPrompt, "auto", "sess-edit")).thenReturn("edited");
      when(adapter.wrapOpenAi("edited", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(ResponseEntity.class, result);
      verify(dispatch).dispatch(expectedPrompt, "auto", "sess-edit");
      verify(dispatch, never()).findMcpTool(any());
    }

    @Test
    @DisplayName(
        "referring phrase without any prior generated image falls through to normal dispatch")
    void referringPhraseWithoutPriorImageFallsThrough() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages.addObject().put("role", "assistant").put("content", "Sure, what would you like?");
      messages.addObject().put("role", "user").put("content", "that image, but bigger");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("that image, but bigger");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-nofollow");
      when(dispatch.findMcpTool("that image, but bigger")).thenReturn(null);
      when(dispatch.dispatch("that image, but bigger", "auto", "sess-nofollow")).thenReturn("ok");
      when(adapter.wrapOpenAi("ok", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(ResponseEntity.class, result);
      verify(dispatch).dispatch("that image, but bigger", "auto", "sess-nofollow");
    }

    @Test
    @DisplayName(
        "prior generated image exists but prompt has no referring phrase — no marker injected")
    void priorImageWithoutReferringPhraseIsIgnored() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages
          .addObject()
          .put("role", "assistant")
          .put(
              "content",
              "![Generated image](http://host/images/a.png)\n\nDownload: http://host/images/a.png");
      messages.addObject().put("role", "user").put("content", "draw a dog now");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI)).thenReturn("draw a dog now");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-fresh");
      when(dispatch.findMcpTool("draw a dog now")).thenReturn("generate_image");
      when(dispatch.dispatch("draw a dog now", "auto", "sess-fresh"))
          .thenReturn("new image result");
      when(adapter.wrapOpenAi("new image result", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(ResponseEntity.class, result);
      verify(dispatch).dispatch("draw a dog now", "auto", "sess-fresh");
    }

    @Test
    @DisplayName("uses the most recent prior generated image when multiple exist")
    void usesMostRecentPriorImage() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      com.fasterxml.jackson.databind.node.ArrayNode messages = body.putArray("messages");
      messages
          .addObject()
          .put("role", "assistant")
          .put(
              "content",
              "![Generated image](http://host/images/old.png)\n\nDownload:"
                  + " http://host/images/old.png");
      messages.addObject().put("role", "user").put("content", "make it green");
      messages
          .addObject()
          .put("role", "assistant")
          .put(
              "content",
              "![Generated image](http://host/images/new.png)\n\nDownload:"
                  + " http://host/images/new.png");
      messages.addObject().put("role", "user").put("content", "that image, but with a hat");

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("that image, but with a hat");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-multi");
      String expectedPrompt =
          "[[EDIT_IMAGE_URL:http://host/images/new.png]] that image, but with a hat";
      when(dispatch.dispatch(expectedPrompt, "auto", "sess-multi")).thenReturn("edited");
      when(adapter.wrapOpenAi("edited", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(ResponseEntity.class, result);
      verify(dispatch).dispatch(expectedPrompt, "auto", "sess-multi");
    }

    @Test
    @DisplayName("referring phrase with no messages array at all does not throw and falls through")
    void referringPhraseNoMessagesArray() {
      ObjectNode body = mapper.createObjectNode();
      body.put("stream", false);
      // no "messages" field at all

      when(adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
          .thenReturn("that image, please");
      when(adapter.extractModel(body)).thenReturn("auto");
      when(adapter.extractConversationId(body)).thenReturn(null);
      when(request.getHeader("Authorization")).thenReturn(null);
      when(sessionIdExtractor.extract(request, null, null)).thenReturn("sess-nomsgs");
      when(dispatch.findMcpTool("that image, please")).thenReturn(null);
      when(dispatch.dispatch("that image, please", "auto", "sess-nomsgs")).thenReturn("ok");
      when(adapter.wrapOpenAi("ok", "auto"))
          .thenReturn(mapper.createObjectNode().put("object", "chat.completion"));

      Object result = service.handleChatCompletions(body, request);

      assertInstanceOf(ResponseEntity.class, result);
    }
  }
}
