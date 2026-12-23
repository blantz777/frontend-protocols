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
package net.blantz.protocol.backend;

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
