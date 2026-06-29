package com.lantz.protocol.interfaces;

import com.lantz.mcpserver.config.McpToolProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;

/**
 * Contract between the generic protocol services (Anthropic, OpenAI, Ollama, Gemini) and the
 * deployment-specific routing implementation.
 *
 * <p>Protocol services depend only on this interface; {@code
 * com.lantz.airouter.service.ClusterService} is the private-cluster implementation. This is the
 * seam that lets the protocol layer ship as the {@code com.lantz:frontend-protocols} library
 * without pulling in any cluster-specific code.
 */
@ConditionalOnMissingClass("com.lantz.protocol.DispatchService")
public interface DispatchService {

  /**
   * Routes a prompt to the appropriate agent based on the model hint and returns the text response.
   *
   * @param prompt the user prompt
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @param sessionId optional session identifier for memory continuity
   * @return the agent's text response
   */
  String dispatch(String prompt, String modelHint, String sessionId);

  /**
   * Routes a prompt directly to a resolved specialist category, bypassing model-hint resolution.
   *
   * @param category the specialist category (e.g. {@code plan}, {@code code}, {@code review})
   * @param sessionId optional session identifier for memory continuity
   * @param prompt the user prompt
   * @return the agent's text response
   */
  String routeByCategory(String category, String sessionId, String prompt);

  /**
   * Resolves a model hint to a specialist category, or {@code null} if it maps to no specialist.
   *
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @return the specialist category, or {@code null} for the default (fast) path
   */
  String resolveSpecialistCategory(String modelHint);

  /**
   * Returns the name of the MCP tool that matches the prompt, or {@code null} if none applies.
   *
   * @param prompt the user prompt
   * @return the matching MCP tool name, or {@code null}
   */
  String findMcpTool(String prompt);

  /**
   * Returns the MCP server name advertised to clients during the {@code initialize} handshake.
   *
   * @return the MCP server name
   */
  String getMcpServerName();

  /**
   * Returns the provider of MCP tool definitions and dispatch for this deployment.
   *
   * @return the MCP tool provider
   */
  McpToolProvider getMcpTools();

  /**
   * Records a user/assistant exchange to conversation memory for the given session. Called after
   * tool-handled responses so that follow-up prompts can be resolved in context. Default
   * implementation is a no-op; override in the consuming application to write to the session store.
   *
   * @param userMessage the user's original prompt
   * @param assistantMessage the assistant's response (narrated tool output or direct answer)
   * @param sessionId the session identifier
   */
  default void recordToMemory(String userMessage, String assistantMessage, String sessionId) {}
}
