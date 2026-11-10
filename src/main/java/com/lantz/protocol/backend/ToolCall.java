package com.lantz.protocol.backend;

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
