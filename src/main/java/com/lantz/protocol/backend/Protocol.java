package com.lantz.protocol.backend;

/** The client wire format a {@link ChatRequest} arrived in. */
public enum Protocol {
  /** OpenAI Chat Completions ({@code /v1/chat/completions}) — Continue.dev, Spock, React apps. */
  OPENAI,
  /** Ollama ({@code /api/chat}, {@code /api/generate}) — OpenWebUI, Reins, the Ollama CLI. */
  OLLAMA,
  /** Anthropic Messages ({@code /v1/messages}) — Claude Code. */
  ANTHROPIC,
  /** Google Gemini ({@code generateContent}, {@code streamGenerateContent}) — Gemini CLI. */
  GEMINI
}
