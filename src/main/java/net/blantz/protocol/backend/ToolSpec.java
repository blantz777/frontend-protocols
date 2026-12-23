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
