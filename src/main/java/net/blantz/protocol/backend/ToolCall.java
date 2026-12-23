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
 * One call of a client tool: made by the model in an answer ({@link ChatEvent.ToolCalls}), or
 * recorded in an earlier assistant turn of the conversation ({@link Message#toolCalls()}).
 *
 * @param id the call's id, which the client echoes back with the result; {@code null} lets the
 *     protocol encoder make one
 * @param name the tool's name
 * @param arguments the arguments as a JSON object
 */
public record ToolCall(String id, String name, JsonNode arguments) {}
