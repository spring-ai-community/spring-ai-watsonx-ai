/*
 * Copyright 2025-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springaicommunity.watsonx.chat;

import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.watsonx.chat.WatsonxAiChatRequest.TextChatParameterFunction;
import org.springaicommunity.watsonx.chat.WatsonxAiChatRequest.TextChatParameterTool;
import org.springaicommunity.watsonx.chat.WatsonxAiChatResponse.TextChatDetectionResult;
import org.springaicommunity.watsonx.chat.WatsonxAiChatResponse.TextChatDetections;
import org.springaicommunity.watsonx.chat.WatsonxAiChatResponse.TextChatModerationResult;
import org.springaicommunity.watsonx.chat.message.TextChatMessage;
import org.springaicommunity.watsonx.chat.message.TextChatMessage.TextChatFunctionCall;
import org.springaicommunity.watsonx.chat.message.user.TextChatUserContent;
import org.springaicommunity.watsonx.chat.util.ChatRole;
import org.springaicommunity.watsonx.chat.util.JsonArgumentsNormalizer;
import org.springaicommunity.watsonx.util.WatsonxAiWarnings;
import org.springaicommunity.watsonx.chat.util.ToolType;
import org.springaicommunity.watsonx.chat.util.audio.AudioFormat;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.metadata.PromptMetadata;
import org.springframework.ai.chat.metadata.PromptMetadata.PromptFilterMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationConvention;
import org.springframework.ai.chat.observation.ChatModelObservationDocumentation;
import org.springframework.ai.chat.observation.DefaultChatModelObservationConvention;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.ai.support.UsageCalculator;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.JsonHelper;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

/**
 * {@link ChatModel} and {@link org.springframework.ai.chat.model.StreamingChatModel}
 * implementation that provides access to watsonx supported language models.
 *
 * @author Tristan Mahinay
 * @since 1.0.0
 */
public class WatsonxAiChatModel implements ChatModel {

	/**
	 * The key of the {@link ChatResponseMetadata} entry that holds the moderation results
	 * of the response, by moderation such as {@code hap}, {@code pii} and
	 * {@code granite_guardian}: a {@code Map<String, List<TextChatModerationResult>>}.
	 * Results found in the input are also in
	 * {@link ChatResponseMetadata#getPromptMetadata()}.
	 * @since 2.3.0
	 */
	public static final String MODERATIONS_METADATA_KEY = "moderations";

	/**
	 * The key of the detections of the moderations, which watsonx.ai returns but doesn't
	 * document, so they may be missing. In the {@link ChatGenerationMetadata}, it holds
	 * what the moderations found in the output of that generation, a
	 * {@code List<TextChatDetectionResult>}. In the {@link ChatResponseMetadata}, it
	 * holds all the detections, a {@code TextChatDetections}, with the index of the
	 * message of the request in which each input detection was found.
	 * @since 2.3.0
	 */
	public static final String DETECTIONS_METADATA_KEY = "detections";

	private static final Logger logger = LoggerFactory.getLogger(WatsonxAiChatModel.class);

	private static final ChatModelObservationConvention DEFAULT_OBSERVATION_CONVENTION = new DefaultChatModelObservationConvention();

	private static final ToolCallingManager DEFAULT_TOOL_CALLING_MANAGER = ToolCallingManager.builder().build();

	private static final JsonHelper JSON_HELPER = new JsonHelper();

	/**
	 * Finish reasons that carry a complete tool call. A named tool choice finishes with
	 * {@code "stop"} instead of {@code "tool_calls"}; a tool call cut off by the token
	 * limit ({@code "length"}) has incomplete JSON arguments and must be dropped.
	 */
	private static final Set<String> TOOL_CALL_FINISH_REASONS = Set.of("tool_calls", "stop");

	private final WatsonxAiChatApi watsonxAiChatApi;

	private final WatsonxAiChatOptions defaultOptions;

	private final ObservationRegistry observationRegistry;

	private final ToolCallingManager toolCallingManager;

	private final RetryTemplate retryTemplate;

	private ChatModelObservationConvention observationConvention = DEFAULT_OBSERVATION_CONVENTION;

	private WatsonxAiChatModel(final WatsonxAiChatApi watsonxAiChatApi, final WatsonxAiChatOptions defaultOptions,
			final ObservationRegistry observationRegistry, final ToolCallingManager toolCallingManager,
			final RetryTemplate retryTemplate) {
		Assert.notNull(watsonxAiChatApi, "Watsonx.ai Chat API must not be null");
		Assert.notNull(defaultOptions, "Default watsonx.ai Chat options must not be null");
		Assert.notNull(observationRegistry, "observationRegistry must not be null");
		Assert.notNull(toolCallingManager, "toolCallingManager must not be null");
		Assert.notNull(retryTemplate, "retryTemplate must not be null");

		this.watsonxAiChatApi = watsonxAiChatApi;
		this.defaultOptions = defaultOptions;
		this.toolCallingManager = toolCallingManager;
		this.observationRegistry = observationRegistry;
		this.retryTemplate = retryTemplate;
	}

	@Override
	public ChatResponse call(Prompt prompt) {

		Prompt requestPrompt = buildRequestPrompt(prompt);
		return this.internalCall(requestPrompt, null);
	}

	@Override
	public Flux<ChatResponse> stream(Prompt prompt) {

		Prompt requestPrompt = buildRequestPrompt(prompt);
		return internalStream(requestPrompt);
	}

	private ChatResponse internalCall(Prompt prompt, ChatResponse previousChatResponse) {
		WatsonxAiChatRequest createRequest = createRequest(prompt);
		String deploymentId = deploymentIdOf(prompt);

		ChatModelObservationContext observationContext = ChatModelObservationContext.builder()
			.prompt(prompt)
			.provider("watsonx-ai")
			.build();

		ChatResponse response = ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
			.observation(this.observationConvention, DEFAULT_OBSERVATION_CONVENTION, () -> observationContext,
					this.observationRegistry)
			.observe(() -> {
				ResponseEntity<WatsonxAiChatResponse> completionEntity = RetryUtils.execute(this.retryTemplate,
						() -> (deploymentId != null) ? this.watsonxAiChatApi.deploymentChat(deploymentId, createRequest)
								: this.watsonxAiChatApi.chat(createRequest));

				var chatCompletion = completionEntity.getBody();

				if (chatCompletion == null) {
					// At debug level, as Spring AI does: the prompt can carry sensitive
					// data
					logger.debug("No chat completion returned for prompt: {}", prompt);
					return new ChatResponse(List.of());
				}

				List<WatsonxAiChatResponse.TextChatResultChoice> choices = chatCompletion.choices();
				if (choices == null) {
					logger.debug("No choices returned for prompt: {}", prompt);
					return new ChatResponse(List.of());
				}

				List<Generation> generations = choices.stream().map(choice -> {
					// A request blocked by a moderation has a choice without a message
					WatsonxAiChatResponse.TextChatResultMessage message = choice.message();
					Map<String, Object> metadata = Map.of("id", chatCompletion.id() != null ? chatCompletion.id() : "",
							"role", (message != null && message.role() != null) ? message.role().name() : "", "index",
							choice.index() != null ? choice.index() : 0, "finishReason",
							choice.finishReason() != null ? choice.finishReason() : "", "refusal",
							(message != null && StringUtils.hasText(message.refusal())) ? message.refusal() : "");
					return buildGeneration(choice, metadata, createRequest, chatCompletion.moderations(),
							chatCompletion.detections());
				}).toList();

				// Current usage
				WatsonxAiChatResponse.TextChatUsage usage = chatCompletion.usage();
				Usage currentChatResponseUsage = usage != null ? getDefaultUsage(usage) : new EmptyUsage();
				Usage accumulatedUsage = UsageCalculator.getCumulativeUsage(currentChatResponseUsage,
						previousChatResponse);
				ChatResponse chatResponse = new ChatResponse(generations, from(chatCompletion, accumulatedUsage));

				observationContext.setResponse(chatResponse);

				return chatResponse;
			});

		return response;
	}

	private Flux<ChatResponse> internalStream(Prompt prompt) {
		return Flux.deferContextual(contextView -> {
			WatsonxAiChatRequest request = createRequest(prompt);

			String deploymentId = deploymentIdOf(prompt);
			Flux<WatsonxAiChatStream> completionChunks = (deploymentId != null)
					? this.watsonxAiChatApi.deploymentStream(deploymentId, request)
					: this.watsonxAiChatApi.stream(request);

			final ChatModelObservationContext observationContext = ChatModelObservationContext.builder()
				.prompt(prompt)
				.provider("watsonx-ai")
				.build();

			ConcurrentHashMap<String, String> roleTracker = new ConcurrentHashMap<>();

			Flux<ChatResponse> chatResponse = completionChunks.map(chatCompletion -> {
				try {
					String id = chatCompletion.id() == null ? "NO_ID" : chatCompletion.id();

					List<Generation> generations = chatCompletion.choices() != null
							? chatCompletion.choices().stream().map(choice -> {
								// A request blocked by a moderation has no delta
								WatsonxAiChatStream.TextChatResultDelta delta = choice.delta();
								if (delta != null && delta.role() != null) {
									roleTracker.putIfAbsent(id, delta.role().name());
								}

								Map<String, Object> metadata = Map.of("id", id, "role",
										roleTracker.getOrDefault(id, ""), "index",
										choice.index() != null ? choice.index() : 0, "finishReason",
										choice.finishReason() != null ? choice.finishReason() : "", "refusal",
										(delta != null && StringUtils.hasText(delta.refusal())) ? delta.refusal() : "");

								return buildGenerationFromStream(choice, metadata, request,
										chatCompletion.moderations(), chatCompletion.detections());
							}).toList() : List.of();

					WatsonxAiChatResponse.TextChatUsage usage = chatCompletion.usage();
					Usage currentChatResponseUsage = usage != null ? getDefaultUsage(usage) : new EmptyUsage();

					return new ChatResponse(generations, fromStream(chatCompletion, currentChatResponseUsage));
				}
				catch (Exception e) {
					logger.error("Error processing chat completion", e);
					return new ChatResponse(List.of());
				}
			});

			return new MessageAggregator().aggregate(chatResponse, observationContext::setResponse);
		});
	}

	private Generation buildGeneration(WatsonxAiChatResponse.TextChatResultChoice choice, Map<String, Object> metadata,
			WatsonxAiChatRequest request, Map<String, List<TextChatModerationResult>> moderations,
			TextChatDetections detections) {

		WatsonxAiChatResponse.TextChatResultMessage message = choice.message();

		// Take the tool calls only when the model finished them: "tool_calls", or "stop"
		// for a named tool choice. A tool call cut off by the token limit ("length") has
		// incomplete JSON arguments and must be dropped, as before this fix.
		List<AssistantMessage.ToolCall> toolCalls = List.of();
		if (choice.finishReason() != null && TOOL_CALL_FINISH_REASONS.contains(choice.finishReason()) && message != null
				&& message.toolCalls() != null) {
			toolCalls = message.toolCalls()
				.stream()
				.filter(toolCall -> toolCall.function() != null && StringUtils.hasText(toolCall.function().name()))
				.map(toolCall -> new AssistantMessage.ToolCall(toolCall.id(), "function", toolCall.function().name(),
						JsonArgumentsNormalizer.normalize(toolCall.function().arguments())))
				.toList();
		}

		var generationMetadataBuilder = ChatGenerationMetadata.builder()
			.finishReason(choice.finishReason() != null ? choice.finishReason() : "");
		if (Boolean.TRUE.equals(request.logprobs())) {
			generationMetadataBuilder.metadata("logprobs", choice.logprobs());
		}

		Set<String> blockingModerations = blockingModerations(message == null, choice.finishReason(), moderations);
		if (!blockingModerations.isEmpty()) {
			generationMetadataBuilder.finishReasonCategory(FinishReasonCategory.FILTERED)
				.contentFilters(blockingModerations);
		}
		List<TextChatDetectionResult> outputDetections = outputDetections(detections, choice.index());
		if (!outputDetections.isEmpty()) {
			generationMetadataBuilder.metadata(DETECTIONS_METADATA_KEY, outputDetections);
		}

		List<Media> media = new ArrayList<>();
		String textContent = (message != null) ? message.content() : "";

		var assistantMessage = AssistantMessage.builder()
			.content(textContent)
			.properties(metadata)
			.toolCalls(toolCalls)
			.media(media)
			.build();
		return new Generation(assistantMessage, generationMetadataBuilder.build());
	}

	private Generation buildGenerationFromStream(WatsonxAiChatStream.TextChatResultChoiceStream choice,
			Map<String, Object> metadata, WatsonxAiChatRequest request,
			Map<String, List<TextChatModerationResult>> moderations, TextChatDetections detections) {

		// Take the tool calls only when the model finished them: "tool_calls", or "stop"
		// for a named tool choice. A tool call cut off by the token limit ("length") has
		// incomplete JSON arguments and must be dropped, as before this fix.
		List<AssistantMessage.ToolCall> toolCalls = List.of();
		if (choice.finishReason() != null && TOOL_CALL_FINISH_REASONS.contains(choice.finishReason())
				&& choice.delta() != null && choice.delta().toolCalls() != null) {
			toolCalls = choice.delta()
				.toolCalls()
				.stream()
				.filter(toolCall -> toolCall.function() != null && StringUtils.hasText(toolCall.function().name()))
				.map(toolCall -> new AssistantMessage.ToolCall(toolCall.id(), "function", toolCall.function().name(),
						JsonArgumentsNormalizer.normalize(toolCall.function().arguments())))
				.toList();
		}

		var generationMetadataBuilder = ChatGenerationMetadata.builder()
			.finishReason(choice.finishReason() != null ? choice.finishReason() : "");
		if (Boolean.TRUE.equals(request.logprobs())) {
			generationMetadataBuilder.metadata("logprobs", choice.logprobs());
		}

		Set<String> blockingModerations = blockingModerations(choice.delta() == null, choice.finishReason(),
				moderations);
		if (!blockingModerations.isEmpty()) {
			generationMetadataBuilder.finishReasonCategory(FinishReasonCategory.FILTERED)
				.contentFilters(blockingModerations);
		}
		List<TextChatDetectionResult> outputDetections = outputDetections(detections, choice.index());
		if (!outputDetections.isEmpty()) {
			generationMetadataBuilder.metadata(DETECTIONS_METADATA_KEY, outputDetections);
		}

		List<Media> media = new ArrayList<>();
		String textContent = (choice.delta() != null) ? choice.delta().content() : "";

		var assistantMessage = AssistantMessage.builder()
			.content(textContent)
			.properties(metadata)
			.toolCalls(toolCalls)
			.media(media)
			.build();
		return new Generation(assistantMessage, generationMetadataBuilder.build());
	}

	private WatsonxAiChatRequest createRequest(Prompt prompt) {
		WatsonxAiChatOptions requestOptions = (WatsonxAiChatOptions) Objects.requireNonNull(prompt.getOptions());

		// A deployment rejects system messages, so their text goes into the first user
		// message
		List<Message> messages = (deploymentIdOf(prompt) != null) ? withoutSystemMessages(prompt.getInstructions())
				: prompt.getInstructions();

		List<TextChatMessage> chatMessages = messages.stream().map(message -> {
			if (MessageType.ASSISTANT.equals(message.getMessageType())) {
				var assistantMessage = (AssistantMessage) message;

				if (!CollectionUtils.isEmpty(assistantMessage.getToolCalls())) {
					List<TextChatMessage.TextChatToolCall> toolCalls = assistantMessage.getToolCalls()
						.stream()
						.map(toolCall -> new TextChatMessage.TextChatToolCall(toolCall.id(), ToolType.FUNCTION,
								new TextChatFunctionCall(toolCall.name(), toolCall.arguments())))
						.toList();

					return List.of(new TextChatMessage(assistantMessage.getText(), null, null, toolCalls));
				}
				// The role must be explicit: TextChatMessage(String, String) is a system
				// message
				return List
					.of(new TextChatMessage(ChatRole.ASSISTANT, null, assistantMessage.getText(), null, null, null));
			}
			else if (MessageType.SYSTEM.equals(message.getMessageType())) {

				return List.of(new TextChatMessage(message.getText(), null));
			}
			else if (MessageType.TOOL.equals(message.getMessageType())) {
				var toolResponseMessage = (ToolResponseMessage) message;

				toolResponseMessage.getResponses()
					.forEach(response -> Assert.isTrue(Objects.nonNull(response.id()),
							"Tool response id must not be null"));

				return toolResponseMessage.getResponses()
					.stream()
					.map(toolResponse -> new TextChatMessage(toolResponse.responseData(), toolResponse.name(),
							toolResponse.id()))
					.toList();
			}
			else if (MessageType.USER.equals(message.getMessageType())) {
				var userMessage = (UserMessage) message;
				Object content = userMessage.getText();
				if (!CollectionUtils.isEmpty(userMessage.getMedia())) {
					List<TextChatUserContent> contentList = new ArrayList<>(
							List.of(new TextChatUserContent((String) content)));

					contentList.addAll(userMessage.getMedia().stream().map(this::mapToUserMediaContent).toList());

					content = contentList;
				}

				return List.of(new TextChatMessage(content, null));
			}

			throw new IllegalArgumentException("Unsupported message type: " + message.getMessageType());
		}).flatMap(List::stream).toList();

		// A named tool choice or "required" forces a tool call: after a tool result,
		// leave it out so the model can answer, or it calls the tool again on every turn
		// of the tool calling loop. Worked out once and used for both a model and a
		// deployment request.
		boolean afterToolResult = !prompt.getInstructions().isEmpty() && MessageType.TOOL
			.equals(prompt.getInstructions().get(prompt.getInstructions().size() - 1).getMessageType());
		boolean forcedToolChoiceOption = "required".equals(requestOptions.getToolChoiceOption());
		String toolChoiceOption = (afterToolResult && forcedToolChoiceOption) ? null
				: requestOptions.getToolChoiceOption();
		WatsonxAiChatRequest.TextChatToolChoiceTool toolChoice = afterToolResult ? null
				: requestOptions.getToolChoice();

		if (StringUtils.hasText(requestOptions.getDeploymentId())) {
			// A deployment decides the model and its parameters: watsonx.ai rejects any
			// other field than messages, tools and the tool choice
			WatsonxAiChatRequest.Builder deploymentRequestBuilder = WatsonxAiChatRequest.builder()
				.messages(chatMessages)
				.toolChoiceOption(toolChoiceOption)
				.toolChoice(toolChoice);
			List<TextChatParameterTool> tools = requestTools(requestOptions);
			if (!tools.isEmpty()) {
				deploymentRequestBuilder.tools(tools);
			}
			return deploymentRequestBuilder.build();
		}

		WatsonxAiChatRequest.Builder requestBuilder = WatsonxAiChatRequest.builder()
			.messages(chatMessages)
			.model(requestOptions.getModel())
			.temperature(requestOptions.getTemperature())
			.topP(requestOptions.getTopP())
			.maxTokens(requestOptions.getMaxTokens())
			.maxCompletionTokens(requestOptions.getMaxCompletionTokens())
			.n(requestOptions.getN())
			.presencePenalty(requestOptions.getPresencePenalty())
			.frequencyPenalty(requestOptions.getFrequencyPenalty())
			.stopSequences(requestOptions.getStopSequences())
			.logprobs(requestOptions.getLogprobs())
			.topLogprobs(requestOptions.getTopLogprobs())
			.logitBias(requestOptions.getLogitBias())
			.seed(requestOptions.getSeed())
			.timeLimit(requestOptions.getTimeLimit())
			.responseFormat(requestOptions.getResponseFormat())
			.guidedChoice(requestOptions.getGuidedChoice())
			.guidedRegex(requestOptions.getGuidedRegex())
			.guidedGrammar(requestOptions.getGuidedGrammar())
			.guidedJson(requestOptions.getGuidedJson())
			.chatTemplateKwargs(requestOptions.getChatTemplateKwargs())
			.includeReasoning(requestOptions.includeReasoningIfSet())
			.reasoningEffort(requestOptions.getReasoningEffort())
			.toolChoiceOption(toolChoiceOption)
			.toolChoice(toolChoice)
			.moderations(requestOptions.getModerations())
			.additionalProperties(requestOptions.getAdditionalProperties());

		List<TextChatParameterTool> tools = requestTools(requestOptions);
		if (!tools.isEmpty()) {
			requestBuilder.tools(tools);
		}

		return requestBuilder.build();
	}

	/**
	 * The tools from tool callbacks, then the options' own tools. On the same name, the
	 * tool callback wins, because it's the one that can run.
	 */
	private List<TextChatParameterTool> requestTools(WatsonxAiChatOptions requestOptions) {
		List<TextChatParameterTool> tools = new ArrayList<>();
		List<ToolDefinition> toolDefinitions = this.toolCallingManager.resolveToolDefinitions(requestOptions);
		if (!CollectionUtils.isEmpty(toolDefinitions)) {
			tools.addAll(this.getFunctionTools(toolDefinitions));
		}
		if (!CollectionUtils.isEmpty(requestOptions.getTools())) {
			Set<String> names = tools.stream().map(tool -> tool.function().name()).collect(Collectors.toSet());
			requestOptions.getTools()
				.stream()
				.filter(tool -> tool.function() == null || !names.contains(tool.function().name()))
				.forEach(tools::add);
		}
		return tools;
	}

	/**
	 * Moves the text of the system messages to the start of the first user message,
	 * because watsonx.ai rejects a system message in a deployment request
	 * ({@code Deployment text chat request cannot contain 'system' role in 'messages'}).
	 * The other messages keep their order. Without a user message, a user message with
	 * the system text takes the place of the first system message.
	 * @param messages the messages of the prompt
	 * @return the messages without system messages
	 */
	static List<Message> withoutSystemMessages(List<Message> messages) {
		List<Message> systemMessages = messages.stream()
			.filter(message -> MessageType.SYSTEM.equals(message.getMessageType()))
			.toList();
		if (systemMessages.isEmpty()) {
			return messages;
		}
		String systemText = systemMessages.stream()
			.map(Message::getText)
			.filter(StringUtils::hasText)
			.collect(Collectors.joining("\n\n"));

		List<Message> result = new ArrayList<>();
		boolean systemTextAdded = !StringUtils.hasText(systemText);
		int firstSystemIndex = -1;
		for (int i = 0; i < messages.size(); i++) {
			Message message = messages.get(i);
			if (MessageType.SYSTEM.equals(message.getMessageType())) {
				if (firstSystemIndex < 0) {
					firstSystemIndex = i;
				}
				continue;
			}
			if (!systemTextAdded && message instanceof UserMessage userMessage) {
				String userText = userMessage.getText();
				result.add(userMessage.mutate()
					.text(StringUtils.hasText(userText) ? systemText + "\n\n" + userText : systemText)
					.build());
				systemTextAdded = true;
				continue;
			}
			result.add(message);
		}
		if (!systemTextAdded) {
			// No message before the first system message is a system message, so its
			// index is also its place among the other messages
			result.add(firstSystemIndex, new UserMessage(systemText));
		}
		if (StringUtils.hasText(systemText)) {
			logger.debug("watsonx.ai deployments don't accept system messages: put {} system message(s) into the "
					+ "first user message", systemMessages.size());
		}
		return result;
	}

	private static String deploymentIdOf(Prompt prompt) {
		String deploymentId = (prompt.getOptions() instanceof WatsonxAiChatOptions options) ? options.getDeploymentId()
				: null;
		return StringUtils.hasText(deploymentId) ? deploymentId : null;
	}

	private Prompt buildRequestPrompt(Prompt prompt) {
		// Start from the default options and take every value the prompt's options set,
		// as ChatClient does, so a call with its own options (e.g. only a temperature)
		// still gets the default model or deployment
		WatsonxAiChatOptions.Builder options = this.getOptions().mutate();
		if (prompt.getOptions() != null) {
			options.combineWith(prompt.getOptions().mutate());
		}
		return prompt.mutate().chatOptions(options.build()).build();
	}

	private TextChatUserContent mapToUserMediaContent(Media media) {
		var mimeType = media.getMimeType();

		if (MimeTypeUtils.parseMimeType("audio/mp3").equals(mimeType)) {
			return new TextChatUserContent(
					new TextChatUserContent.TextChatUserInputAudio(fromAudioData(media.getData()), AudioFormat.MP3),
					null);
		}
		if (MimeTypeUtils.parseMimeType("audio/wav").equals(mimeType)) {
			return new TextChatUserContent(
					new TextChatUserContent.TextChatUserInputAudio(fromAudioData(media.getData()), AudioFormat.WAV),
					null);
		}
		if (mimeType.getType().equals("video")) {
			return new TextChatUserContent(new TextChatUserContent.TextChatUserVideoUrl(
					this.fromMediaData(media.getMimeType(), media.getData())), null);
		}

		if (mimeType.getType().equals("image")) {
			return new TextChatUserContent(new TextChatUserContent.TextChatUserImageUrl(
					this.fromMediaData(media.getMimeType(), media.getData())), null);
		}

		throw new IllegalArgumentException("Unsupported user media type: " + mimeType);
	}

	private String fromMediaData(MimeType mimeType, Object mediaContentData) {
		if (mediaContentData instanceof String text) {
			return text;
		}

		if (mediaContentData instanceof byte[] bytes) {
			// A data URL, used for image and video content
			return String.format("data:%s;base64,%s", mimeType.toString(), Base64.getEncoder().encodeToString(bytes));
		}

		throw new IllegalArgumentException(
				"Unsupported media content data type: " + mediaContentData.getClass().getName());
	}

	private String fromAudioData(Object audioData) {
		if (audioData instanceof byte[] bytes) {
			return Base64.getEncoder().encodeToString(bytes);
		}

		throw new IllegalArgumentException("Unsupported audio content data type: " + audioData.getClass().getName());
	}

	private List<WatsonxAiChatRequest.TextChatParameterTool> getFunctionTools(List<ToolDefinition> toolDefinitions) {
		return toolDefinitions.stream().map(toolDefinition -> {
			var parameters = JSON_HELPER.fromJsonToMap(toolDefinition.inputSchema());
			return new TextChatParameterTool(ToolType.FUNCTION,
					new TextChatParameterFunction(toolDefinition.name(), toolDefinition.description(), parameters));
		}).toList();
	}

	/**
	 * The moderations that blocked the request. watsonx.ai doesn't send a flagged input
	 * to the model: the choice has no message and no finish reason, and the response has
	 * the results that the moderations found in the input. A flagged output is returned
	 * and only reported, so it blocks nothing.
	 * @param noMessage whether the choice has no message (or no delta, in a stream)
	 * @param finishReason the finish reason of the choice
	 * @param moderations the moderation results of the response
	 * @return the names of the moderations that flagged the input, such as {@code hap},
	 * or an empty set when the request was not blocked
	 */
	static Set<String> blockingModerations(boolean noMessage, String finishReason,
			Map<String, List<TextChatModerationResult>> moderations) {
		if (!noMessage || finishReason != null || CollectionUtils.isEmpty(moderations)) {
			return Set.of();
		}
		return new LinkedHashSet<>(inputResults(moderations).keySet());
	}

	/**
	 * The moderation results found in the input, by moderation.
	 */
	private static Map<String, List<TextChatModerationResult>> inputResults(
			Map<String, List<TextChatModerationResult>> moderations) {
		Map<String, List<TextChatModerationResult>> inputResults = new LinkedHashMap<>();
		moderations.forEach((moderation, results) -> {
			List<TextChatModerationResult> found = (results != null)
					? results.stream().filter(result -> result != null && Boolean.TRUE.equals(result.input())).toList()
					: List.of();
			if (!found.isEmpty()) {
				inputResults.put(moderation, found);
			}
		});
		return inputResults;
	}

	/**
	 * What the moderations found in the output of a choice, from the detections of the
	 * response. Nothing when the response has no detections, which watsonx.ai doesn't
	 * document. A detection or a choice without an index can't be told apart from the
	 * others, so the detection is left in the response metadata only.
	 * @param detections the detections of the response, or {@code null}
	 * @param choiceIndex the index of the choice
	 * @return the detection results of the choice, possibly empty
	 */
	static List<TextChatDetectionResult> outputDetections(TextChatDetections detections, Integer choiceIndex) {
		if (detections == null || detections.output() == null || choiceIndex == null) {
			return List.of();
		}
		int index = choiceIndex;
		return detections.output()
			.stream()
			.filter(choiceDetections -> choiceDetections != null && choiceDetections.results() != null
					&& choiceDetections.choiceIndex() != null && index == choiceDetections.choiceIndex())
			.flatMap(choiceDetections -> choiceDetections.results().stream())
			.filter(Objects::nonNull)
			.toList();
	}

	/**
	 * Adds the detections to the response metadata, when they found something.
	 */
	private static void addDetections(ChatResponseMetadata.Builder builder, TextChatDetections detections) {
		if (detections == null) {
			return;
		}
		boolean found = (detections.input() != null && detections.input()
			.stream()
			.anyMatch(messageDetections -> messageDetections != null && hasResult(messageDetections.results())))
				|| (detections.output() != null && detections.output()
					.stream()
					.anyMatch(choiceDetections -> choiceDetections != null && hasResult(choiceDetections.results())));
		if (found) {
			builder.keyValue(DETECTIONS_METADATA_KEY, detections);
		}
	}

	private static boolean hasResult(List<TextChatDetectionResult> results) {
		return results != null && results.stream().anyMatch(Objects::nonNull);
	}

	/**
	 * Adds the moderation results, if any, to the response metadata: all of them under
	 * {@link #MODERATIONS_METADATA_KEY}, and the ones found in the input as the content
	 * filter metadata of the prompt, as {@link PromptMetadata} is meant for.
	 */
	private static void addModerations(ChatResponseMetadata.Builder builder,
			Map<String, List<TextChatModerationResult>> moderations) {
		if (CollectionUtils.isEmpty(moderations) || moderations.values().stream().allMatch(CollectionUtils::isEmpty)) {
			return;
		}
		builder.keyValue(MODERATIONS_METADATA_KEY, moderations);
		Map<String, List<TextChatModerationResult>> inputResults = inputResults(moderations);
		if (!inputResults.isEmpty()) {
			builder.promptMetadata(PromptMetadata.of(PromptFilterMetadata.from(0, inputResults)));
		}
	}

	private DefaultUsage getDefaultUsage(WatsonxAiChatResponse.TextChatUsage usage) {
		return new DefaultUsage(usage.promptTokens(), usage.completionTokens(), usage.totalTokens());
	}

	private ChatResponseMetadata from(WatsonxAiChatResponse result, Usage usage) {
		Assert.notNull(result, "WatsonxAi ChatResponse must not be null");
		ChatResponseMetadata.Builder builder = ChatResponseMetadata.builder()
			.id(result.id() != null ? result.id() : "")
			.usage(usage)
			.model(result.model() != null ? result.model() : "")
			.keyValue("created", result.created() != null ? result.created() : 0)
			.keyValue("model_version", result.modelVersion() != null ? result.modelVersion() : "");

		addModerations(builder, result.moderations());
		addDetections(builder, result.detections());

		// Add warnings if present
		if (result.system() != null && result.system().warnings() != null) {
			builder.keyValue("warnings", result.system().warnings());
			result.system()
				.warnings()
				.forEach(warning -> WatsonxAiWarnings.log(result.model(), warning.id(), warning.message()));
		}

		return builder.build();
	}

	private ChatResponseMetadata fromStream(WatsonxAiChatStream result, Usage usage) {
		Assert.notNull(result, "WatsonxAi ChatStream must not be null");
		ChatResponseMetadata.Builder builder = ChatResponseMetadata.builder()
			.id(result.id() != null ? result.id() : "")
			.usage(usage)
			.model(result.model() != null ? result.model() : "")
			.keyValue("created", result.created() != null ? result.created() : 0)
			.keyValue("model_version", result.modelVersion() != null ? result.modelVersion() : "");

		addModerations(builder, result.moderations());
		addDetections(builder, result.detections());

		// Add warnings if present
		if (result.system() != null && result.system().warnings() != null) {
			builder.keyValue("warnings", result.system().warnings());
			result.system()
				.warnings()
				.forEach(warning -> WatsonxAiWarnings.log(result.model(), warning.id(), warning.message()));
		}

		return builder.build();
	}

	@Override
	public WatsonxAiChatOptions getOptions() {
		return this.defaultOptions;
	}

	@Override
	@Deprecated(forRemoval = true)
	public WatsonxAiChatOptions getDefaultOptions() {
		return getOptions();
	}

	public void setObservationConvention(ChatModelObservationConvention observationConvention) {
		Assert.notNull(observationConvention, "observationConvention must not be null");
		this.observationConvention = observationConvention;
	}

	public static Builder builder() {
		return new Builder();
	}

	public static final class Builder {

		private WatsonxAiChatApi watsonxAiChatApi;

		private WatsonxAiChatOptions options = WatsonxAiChatOptions.builder().build();

		private ObservationRegistry observationRegistry = ObservationRegistry.NOOP;

		private ToolCallingManager toolCallingManager = DEFAULT_TOOL_CALLING_MANAGER;

		private RetryTemplate retryTemplate = RetryUtils.DEFAULT_RETRY_TEMPLATE;

		public Builder watsonxAiChatApi(WatsonxAiChatApi watsonxAiChatApi) {
			this.watsonxAiChatApi = watsonxAiChatApi;
			return this;
		}

		public Builder options(WatsonxAiChatOptions options) {
			this.options = options;
			return this;
		}

		public Builder observationRegistry(ObservationRegistry observationRegistry) {
			this.observationRegistry = observationRegistry;
			return this;
		}

		@Deprecated(since = "2.0.0", forRemoval = true)
		public Builder toolCallingManager(ToolCallingManager toolCallingManager) {
			this.toolCallingManager = toolCallingManager;
			return this;
		}

		public Builder retryTemplate(RetryTemplate retryTemplate) {
			this.retryTemplate = retryTemplate;
			return this;
		}

		public WatsonxAiChatModel build() {
			return new WatsonxAiChatModel(this.watsonxAiChatApi, this.options, this.observationRegistry,
					this.toolCallingManager, this.retryTemplate);
		}

	}

}
