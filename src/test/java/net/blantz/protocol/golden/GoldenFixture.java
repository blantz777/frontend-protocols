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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.blantz.protocol.SharedController;
import net.blantz.protocol.anthropic.AnthropicController;
import net.blantz.protocol.anthropic.AnthropicErrorAdvice;
import net.blantz.protocol.anthropic.AnthropicService;
import net.blantz.protocol.anthropic.AnthropicUtils;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ChatTurn;
import net.blantz.protocol.backend.CompletionBackend;
import net.blantz.protocol.backend.CompletionRequest;
import net.blantz.protocol.backend.EmbeddingBackend;
import net.blantz.protocol.backend.Embeddings;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.gemini.GeminiAdapter;
import net.blantz.protocol.gemini.GeminiController;
import net.blantz.protocol.gemini.GeminiErrorAdvice;
import net.blantz.protocol.gemini.GeminiService;
import net.blantz.protocol.ollama.OllamaController;
import net.blantz.protocol.ollama.OllamaErrorAdvice;
import net.blantz.protocol.ollama.OllamaService;
import net.blantz.protocol.openai.OpenAiCompletionsController;
import net.blantz.protocol.openai.OpenAiCompletionsService;
import net.blantz.protocol.openai.OpenAiController;
import net.blantz.protocol.openai.OpenAiErrorAdvice;
import net.blantz.protocol.openai.OpenAiService;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Wires the four protocol controllers over a scripted backend. The script says what the backend
 * answers — the live fast stream's tokens, a specialist route's pieces, a non-streaming answer, a
 * tool match, a failure — independently of the backend interface, so the golden tests read the same
 * whatever the seam looks like.
 */
final class GoldenFixture {

  static final String FAST_MODEL = "qwen-fast";

  private final ObjectMapper mapper = new ObjectMapper();

  // ── Script ──────────────────────────────────────────────────────────────
  private List<String> fastPieces = List.of();
  private RuntimeException fastFailure;
  private String category;
  private List<String> categoryPieces = List.of();
  private String progress;
  private String answer = "";
  private RuntimeException failure;
  private final Map<String, String> toolsByPrompt = new HashMap<>();
  private String toolForAny;
  private String fastModel;
  private boolean knownModel;
  private String fallback = "";
  private JsonNode passthrough;
  private JsonNode toolArgs;
  private CountDownLatch routeGate;
  private String nativeText;
  private List<net.blantz.protocol.backend.ToolCall> nativeCalls;
  private Integer nativeInputTokens;

  private List<String> completionPieces;
  private Integer completionTokens;
  private List<float[]> vectors;

  // ── Observations ────────────────────────────────────────────────────────
  final List<CompletionRequest> completionRequests = new ArrayList<>();
  final List<List<String>> embedded = new ArrayList<>();
  final List<List<ChatTurn>> handedHistory = new ArrayList<>();
  final List<ChatRequest> requests = new ArrayList<>();
  final List<String> fastPrompts = new ArrayList<>();
  final List<String> answeredPrompts = new ArrayList<>();
  final List<String> sessions = new ArrayList<>();
  final AtomicInteger routeCalls = new AtomicInteger();

  GoldenFixture fast(final String... pieces) {
    this.fastPieces = List.of(pieces);
    return this;
  }

  /** The model's prompt token count reported with the native calls. */
  GoldenFixture nativeInputTokens(final int tokens) {
    this.nativeInputTokens = tokens;
    return this;
  }

  GoldenFixture fastFails(final RuntimeException e, final String... piecesFirst) {
    this.fastPieces = List.of(piecesFirst);
    this.fastFailure = e;
    return this;
  }

  /** A specialist route answers in {@code pieces} (one piece when it doesn't stream). */
  GoldenFixture category(final String name, final String... pieces) {
    this.category = name;
    this.categoryPieces = List.of(pieces);
    return this;
  }

  /** The backend reports progress before the route's pieces. */
  GoldenFixture progress(final String message) {
    this.progress = message;
    return this;
  }

  /** The non-streaming answer (and the answer of a route that runs synchronously). */
  GoldenFixture answer(final String text) {
    this.answer = text;
    return this;
  }

  GoldenFixture fails(final RuntimeException e) {
    this.failure = e;
    return this;
  }

  /** Answers a request that offers client tools with this text, then these native tool calls. */
  GoldenFixture nativeCalls(
      final String text, final List<net.blantz.protocol.backend.ToolCall> calls) {
    this.nativeText = text;
    this.nativeCalls = calls;
    return this;
  }

  /** The application has a completion backend, which answers in these pieces. */
  GoldenFixture completion(final Integer outputTokens, final String... pieces) {
    this.completionPieces = List.of(pieces);
    this.completionTokens = outputTokens;
    return this;
  }

  /** The application has an embedding backend, which answers with these vectors in turn. */
  GoldenFixture embeddings(final float[]... vectors) {
    this.vectors = List.of(vectors);
    return this;
  }

  GoldenFixture tool(final String name) {
    this.toolForAny = name;
    return this;
  }

  /** The tool arguments the backend works out for a client-executed tool. */
  GoldenFixture toolArgs(final String json) {
    try {
      this.toolArgs = mapper.readTree(json);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException(e);
    }
    return this;
  }

  GoldenFixture toolFor(final String prompt, final String name) {
    toolsByPrompt.put(prompt, name);
    return this;
  }

  GoldenFixture fastModel(final String model) {
    this.fastModel = model;
    return this;
  }

  GoldenFixture knownModel() {
    this.knownModel = true;
    return this;
  }

  GoldenFixture fallback(final String categoryName) {
    this.fallback = categoryName;
    return this;
  }

  GoldenFixture passthrough(final JsonNode raw) {
    this.passthrough = raw;
    return this;
  }

  /** Holds every specialist route until {@link #releaseRoutes()}. */
  GoldenFixture gateRoutes() {
    this.routeGate = new CountDownLatch(1);
    return this;
  }

  void releaseRoutes() {
    routeGate.countDown();
  }

  // ── The fake backend ──────────────────────────────────────────────────

  private String toolFor(final String prompt) {
    final String exact = toolsByPrompt.get(prompt);
    return exact != null ? exact : toolForAny;
  }

  private final ChatBackend backend =
      new ChatBackend() {
        @Override
        public void chat(final ChatRequest request, final ChatSink sink) {
          requests.add(request);
          sessions.add(request.sessionId());
          if (request.historyAuthoritative()) handedHistory.add(request.history());
          answer(request, sink);
        }

        @Override
        public List<ModelInfo> models() {
          return List.of(
              new ModelInfo("fast", "Shortcut → FastAgent"),
              new ModelInfo(FAST_MODEL, "Fast model"));
        }

        @Override
        public String defaultModel() {
          return fastModel != null ? fastModel : FAST_MODEL;
        }

        @Override
        public Optional<JsonNode> passthrough(final ChatRequest request) {
          return Optional.ofNullable(passthrough);
        }
      };

  private void answer(final ChatRequest request, final ChatSink sink) {
    if (nativeCalls != null && request.hasClientTools()) {
      if (nativeText != null) sink.text(nativeText);
      sink.accept(new ChatEvent.ToolCalls(nativeCalls, 12, nativeInputTokens));
      return;
    }
    final ChatRequest.ToolResult result = request.toolResult();
    if (result != null) {
      if ("get_weather_forecast".equals(result.toolName())) {
        if (request.stream()) fastStream(request, sink);
        else answerWith(request, sink);
      } else {
        sink.text(result.text());
      }
      return;
    }
    final String tool =
        request.slashTool() != null ? request.slashTool() : toolFor(request.prompt());
    if (tool != null && request.has(ChatRequest.Flag.CLIENT_TOOLS)) {
      final JsonNode args =
          toolArgs != null ? toolArgs : mapper.createObjectNode().put("prompt", request.prompt());
      sink.accept(new ChatEvent.ToolUse("mcp__private-cluster__" + tool, args));
      return;
    }
    if (!request.stream()) {
      answerWith(request, sink);
      return;
    }
    if (category != null || tool != null) {
      routeCalls.incrementAndGet();
      answeredPrompts.add(request.prompt());
      if (routeGate != null) {
        try {
          routeGate.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      if (progress != null) sink.progress(progress);
      if (failure != null) throw failure;
      categoryPieces.forEach(sink::text);
      return;
    }
    if (knownModel || !fallback.isBlank()) {
      answerWith(request, sink);
      return;
    }
    fastStream(request, sink);
  }

  private void answerWith(final ChatRequest request, final ChatSink sink) {
    answeredPrompts.add(request.prompt());
    if (failure != null) throw failure;
    sink.text(answer);
  }

  private void fastStream(final ChatRequest request, final ChatSink sink) {
    fastPrompts.add(request.prompt());
    fastPieces.forEach(sink::text);
    if (fastFailure != null) throw fastFailure;
    sink.accept(new ChatEvent.Done(fastPieces.size()));
  }

  private final CompletionBackend completionBackend =
      (request, sink) -> {
        completionRequests.add(request);
        if (failure != null) throw failure;
        completionPieces.forEach(sink::text);
        sink.accept(new ChatEvent.Done(completionTokens));
      };

  private final EmbeddingBackend embeddingBackend =
      (model, inputs) -> {
        embedded.add(inputs);
        return new Embeddings("all-minilm-l6-v2", vectors.subList(0, inputs.size()), 7);
      };

  MockMvc mvc() {
    final FormatAdapter adapter = new FormatAdapter("private-cluster");
    final SessionIdExtractor sessionIds = new SessionIdExtractor();
    final OpenAiService openAi = new OpenAiService(backend, adapter, sessionIds, 10_000);
    final AnthropicService anthropic =
        new AnthropicService(backend, adapter, sessionIds, new AnthropicUtils(), 10_000);
    final Optional<CompletionBackend> completions =
        Optional.ofNullable(completionPieces == null ? null : completionBackend);
    final Optional<EmbeddingBackend> embedder =
        Optional.ofNullable(vectors == null ? null : embeddingBackend);
    final OllamaService ollama =
        new OllamaService(backend, completions, embedder, adapter, sessionIds);
    final GeminiService gemini =
        new GeminiService(backend, new GeminiAdapter(), sessionIds, mapper);
    return MockMvcBuilders.standaloneSetup(
            new OpenAiController(openAi),
            new AnthropicController(anthropic),
            new OllamaController(ollama),
            new GeminiController(gemini),
            new SharedController(anthropic, openAi),
            new OpenAiCompletionsController(
                new OpenAiCompletionsService(completions, embedder, 10_000)))
        .setControllerAdvice(
            new OpenAiErrorAdvice(),
            new AnthropicErrorAdvice(),
            new OllamaErrorAdvice(),
            new GeminiErrorAdvice())
        .build();
  }
}
