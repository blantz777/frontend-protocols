package com.lantz.protocol.interfaces;

import com.fasterxml.jackson.databind.JsonNode;
import com.lantz.mcpserver.config.McpToolProvider;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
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
   * Routes a prompt to a specialist category like {@link #routeByCategory}, handing the answer to
   * {@code onText} as it is generated so a streaming protocol can forward each piece right away.
   * Returns once the answer is complete.
   *
   * <p>Default implementation calls {@link #routeByCategory} and passes the whole answer as one
   * piece; deployments override it for categories whose agent can stream.
   *
   * @param category the specialist category (e.g. {@code rag}, {@code plan}, {@code code})
   * @param sessionId optional session identifier for memory continuity
   * @param prompt the user prompt
   * @param onText receives each piece of the answer, in order
   */
  default void streamByCategory(
      String category, String sessionId, String prompt, Consumer<String> onText) {
    onText.accept(routeByCategory(category, sessionId, prompt));
  }

  /**
   * Resolves a model hint to a specialist category, or {@code null} if it maps to no specialist.
   *
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @return the specialist category, or {@code null} for the default (fast) path
   */
  String resolveSpecialistCategory(String modelHint);

  /**
   * Resolves the route for a streaming request from its model hint and prompt, or {@code null} for
   * the live fast stream. Lets a deployment classify a prompt-dependent hint (e.g. {@code auto})
   * before choosing between a specialist and live streaming.
   *
   * <p>Default implementation ignores the prompt and returns {@link
   * #resolveSpecialistCategory(String)}.
   *
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @param prompt the user prompt
   * @return the specialist category, or {@code null} for the default (fast) path
   */
  default String resolveStreamingCategory(String modelHint, String prompt) {
    return resolveSpecialistCategory(modelHint);
  }

  /**
   * Session-aware {@link #resolveStreamingCategory(String, String)}: a deployment can read the
   * session's history, e.g. to route a follow-up ("what does its symbol look like?") by the
   * question it refers back to.
   *
   * <p>Default implementation ignores the session.
   *
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @param prompt the user prompt
   * @param sessionId the session, or {@code null}
   * @return the specialist category, or {@code null} for the default (fast) path
   */
  default String resolveStreamingCategory(String modelHint, String prompt, String sessionId) {
    return resolveStreamingCategory(modelHint, prompt);
  }

  /**
   * Hands over the earlier turns a client sent with this request (OpenAI clients resend the whole
   * conversation every turn), so every route — not only the live fast stream — answers with the
   * conversation in view. Called before routing; the current prompt is not included.
   *
   * <p>Default implementation does nothing.
   *
   * @param sessionId the session the turns belong to
   * @param turns the earlier turns, oldest first
   */
  default void useClientHistory(String sessionId, List<ChatTurn> turns) {}

  /**
   * Returns the model to stream live from the default (fast) node for a model hint, or {@link
   * Optional#empty()} when the hint is not served there. Aliases for the fast path (e.g. {@code
   * "fast"}, {@code "auto"}) resolve to the default model; a model the fast node itself serves
   * resolves to that model.
   *
   * <p>Default implementation returns {@link Optional#empty()}, so deployments that don't implement
   * it keep the previous streaming behaviour.
   *
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @return the model to stream from the fast node, or empty if it isn't served there
   */
  default Optional<String> fastStreamModel(String modelHint) {
    return Optional.empty();
  }

  /**
   * Returns whether {@link #dispatch(String, String, String)} can route this model hint — a known
   * alias or a model some backend serves. Lets protocol layers tell an explicit model choice apart
   * from a client that can't choose one (and should get a configured fallback instead).
   *
   * <p>Default implementation returns {@code false}.
   *
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @return {@code true} if the hint names a routable alias or model
   */
  default boolean isKnownModel(String modelHint) {
    return false;
  }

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

  /**
   * Gives the deployment-specific router a chance to handle a request as a raw multimodal
   * passthrough (e.g. vision models receiving {@code image_url} content blocks), bypassing the
   * text-only {@link #dispatch(String, String, String)} pipeline entirely.
   *
   * <p>Image (and other non-text) content cannot survive {@code dispatch(String, ...)} — that
   * method only ever sees an already-extracted plain-text prompt. Models that need the full
   * original request body (including embedded images) must be handled here instead, before any text
   * extraction happens.
   *
   * <p>Default implementation is a no-op ({@link Optional#empty()}), so existing deployments
   * without multimodal routing are unaffected.
   *
   * @param requestBody the full, unmodified OpenAI-format request body
   * @param modelHint optional model or alias from the request (may be {@code null})
   * @return the raw OpenAI-format chat-completion response to return verbatim, or {@link
   *     Optional#empty()} if this request should fall through to the normal text pipeline
   */
  default Optional<JsonNode> tryRawMultimodalPassthrough(JsonNode requestBody, String modelHint) {
    return Optional.empty();
  }
}
