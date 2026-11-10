package com.lantz.protocol.backend;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A tool the client offers the model and runs itself (Anthropic {@code tools[]}, OpenAI and Ollama
 * {@code tools[].function}).
 *
 * @param name the tool's name, exactly as the client will look it up
 * @param description what the tool does, for the model, or an empty string
 * @param inputSchema the JSON Schema of the tool's arguments (an empty object schema when the
 *     client gave none)
 */
public record ToolSpec(String name, String description, JsonNode inputSchema) {

  /** {@code null} description becomes empty. */
  public ToolSpec {
    description = description == null ? "" : description; // NOPMD - UnusedAssignment
  }
}
