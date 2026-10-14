/*
 * Copyright 2026 the original author or authors.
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

package org.springaicommunity.watsonx.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.springframework.ai.util.JsonHelper;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ReactiveHttpInputMessage;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.reactive.function.BodyExtractor;
import org.springframework.web.reactive.function.BodyExtractors;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.util.UriBuilder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reads a watsonx.ai event stream and fails it with the same exception that a synchronous
 * call gets, by passing every error to the configured {@link ResponseErrorHandler}.
 * watsonx.ai reports an error in two ways: as an HTTP error status, or, once the stream
 * has started with HTTP 200, as an {@code event: error} whose data is the error body with
 * its {@code status_code}.
 *
 * @author Ana Katrina Inguengan
 * @since 2.2.0
 */
public final class WatsonxAiStreamErrors {

	private static final ParameterizedTypeReference<ServerSentEvent<String>> SSE_EVENT = new ParameterizedTypeReference<>() {
	};

	/**
	 * The name of the event with which watsonx.ai reports an error once the stream has
	 * started with HTTP 200, such as an invalid argument found by the model:
	 * {@code event: error} with the error body, and its {@code status_code}, as data.
	 */
	private static final String ERROR_EVENT = "error";

	private static final JsonHelper JSON_HELPER = new JsonHelper();

	/**
	 * Reads the events of an event stream. Any other body, such as an HTML page of a
	 * proxy, is read as text, as before, and fails as a chunk that is not JSON.
	 */
	private static final BodyExtractor<Flux<ServerSentEvent<String>>, ReactiveHttpInputMessage> EVENTS = (message,
			context) -> {
		MediaType contentType = message.getHeaders().getContentType();
		if (contentType != null && MediaType.TEXT_EVENT_STREAM.includes(contentType)) {
			return BodyExtractors.toFlux(SSE_EVENT).extract(message, context);
		}
		return BodyExtractors.toFlux(String.class)
			.extract(message, context)
			.map(data -> ServerSentEvent.builder(data).build());
	};

	private WatsonxAiStreamErrors() {
	}

	/**
	 * Sends a request and streams the data of the events of the response. An error
	 * status, or an {@code error} event, fails the stream with the exception that the
	 * handler throws; the chunks sent before an error event have already been emitted.
	 * Call it inside {@link Flux#defer}, so that every subscription sends its own
	 * request.
	 * @param webClient the client to send the request with
	 * @param uri builds the URI of the request
	 * @param request sets the headers and the body of the request
	 * @param responseErrorHandler the handler that synchronous calls use
	 * @return the data of each event
	 */
	public static Flux<String> data(final WebClient webClient, final Function<UriBuilder, URI> uri,
			final Function<WebClient.RequestBodySpec, WebClient.RequestHeadersSpec<?>> request,
			final ResponseErrorHandler responseErrorHandler) {
		// The URI of the request, for the error handler of an error event: the one that
		// was sent, after the filters of the WebClient, or else the one built here
		final AtomicReference<URI> requestUri = new AtomicReference<>();
		final AtomicReference<URI> sentUri = new AtomicReference<>();

		return request.apply(webClient.post().uri(uriBuilder -> {
			URI requested = uri.apply(uriBuilder);
			requestUri.set(requested);
			return requested;
		}).httpRequest(httpRequest -> sentUri.set(httpRequest.getURI())))
			.retrieve()
			.onStatus(HttpStatusCode::isError, response -> toException(response, responseErrorHandler))
			.toEntityFlux(EVENTS)
			.flatMapMany(entity -> Objects.requireNonNullElse(entity.getBody(), Flux.<ServerSentEvent<String>>empty()))
			.concatMap(event -> dataOf((sentUri.get() != null) ? sentUri.get() : requestUri.get(), event,
					responseErrorHandler));
	}

	/**
	 * The exception for an error response of a stream.
	 * @param response the error response
	 * @param responseErrorHandler the handler that synchronous calls use
	 * @return the exception the handler throws, or WebClient's default one
	 */
	public static Mono<Throwable> toException(final ClientResponse response,
			final ResponseErrorHandler responseErrorHandler) {
		// If the body can't be read (connection reset, codec limit), report the status
		// anyway, as Spring's DefaultClientResponse.createException() does
		return response.bodyToMono(byte[].class)
			.onErrorReturn(ex -> !(ex instanceof Error), new byte[0])
			.defaultIfEmpty(new byte[0])
			.map(body -> toError(responseErrorHandler, response.request().getURI(), response.request().getMethod(),
					response.request(), response.statusCode(), response.headers().asHttpHeaders(), body));
	}

	/**
	 * The data of an event of the stream, or the error that an {@code error} event
	 * reports.
	 */
	private static Mono<String> dataOf(final URI requestUri, final ServerSentEvent<String> event,
			final ResponseErrorHandler responseErrorHandler) {
		if (!ERROR_EVENT.equals(event.event())) {
			return Mono.justOrEmpty(event.data());
		}
		String data = (event.data() != null) ? event.data() : "";
		// The data is the error body that a synchronous call gets with the HTTP status
		// in its status_code, so the error is handled as that response would be
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_JSON);
		return Mono.error(toError(responseErrorHandler, requestUri, HttpMethod.POST, null, errorStatusOf(data), headers,
				data.getBytes(StandardCharsets.UTF_8)));
	}

	/**
	 * The HTTP status of an error event: its {@code status_code}, or 500 when it has
	 * none, as for an error that the server didn't classify.
	 */
	private static HttpStatusCode errorStatusOf(final String data) {
		try {
			Map<String, Object> error = JSON_HELPER.fromJsonToMap(data);
			if (error != null && error.get("status_code") instanceof Number statusCode
					&& HttpStatusCode.valueOf(statusCode.intValue()).isError()) {
				return HttpStatusCode.valueOf(statusCode.intValue());
			}
		}
		catch (RuntimeException ex) {
			// Not JSON, or not a status: the default below
		}
		return HttpStatus.INTERNAL_SERVER_ERROR;
	}

	/**
	 * The exception for an error response, from the configured
	 * {@link ResponseErrorHandler}.
	 */
	private static Throwable toError(final ResponseErrorHandler responseErrorHandler, final URI uri,
			final HttpMethod method, final HttpRequest request, final HttpStatusCode status, final HttpHeaders headers,
			final byte[] body) {
		BufferedClientHttpResponse bufferedResponse = new BufferedClientHttpResponse(status, headers, body);
		try {
			if (responseErrorHandler.hasError(bufferedResponse)) {
				responseErrorHandler.handleError(uri, method, bufferedResponse);
			}
		}
		catch (IOException | RuntimeException ex) {
			return ex;
		}
		// The handler didn't throw: fall back to WebClient's default exception
		return WebClientResponseException.create(status, bufferedResponse.getStatusText(), headers, body, null,
				request);
	}

	/**
	 * A {@link ClientHttpResponse} whose body has already been read: the error response
	 * of a stream, or the error that an {@code error} event of the stream reports.
	 */
	private static final class BufferedClientHttpResponse implements ClientHttpResponse {

		private final HttpStatusCode status;

		private final HttpHeaders headers;

		private final byte[] body;

		private BufferedClientHttpResponse(final HttpStatusCode status, final HttpHeaders headers, final byte[] body) {
			this.status = status;
			this.headers = headers;
			this.body = body;
		}

		@Override
		public HttpStatusCode getStatusCode() {
			return this.status;
		}

		@Override
		public String getStatusText() {
			HttpStatus resolved = HttpStatus.resolve(this.status.value());
			return resolved != null ? resolved.getReasonPhrase() : "";
		}

		@Override
		public HttpHeaders getHeaders() {
			return this.headers;
		}

		@Override
		public InputStream getBody() {
			return new ByteArrayInputStream(this.body);
		}

		@Override
		public void close() {
		}

	}

}
