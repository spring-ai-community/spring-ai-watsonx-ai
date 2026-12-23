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

package org.springaicommunity.watsonx.textextraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springaicommunity.watsonx.auth.StubWatsonxAiAuthentication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClient;

/**
 * Integration tests for {@link WatsonxAiTextExtractionApi} using
 * {@link MockRestServiceServer}. The response bodies are taken from real watsonx.ai
 * responses.
 *
 * @author Ana Katrina Inguengan
 * @since 2.0.0
 */
@ExtendWith({ StubWatsonxAiAuthentication.class, OutputCaptureExtension.class })
public class WatsonxAiTextExtractionApiIT {

	private static final String BASE_URL = "https://us-south.ml.cloud.ibm.com";

	private static final String DATAPLATFORM_URL = "https://api.dataplatform.cloud.ibm.com";

	private static final String TEXT_EXTRACTION_ENDPOINT = "/ml/v1/text/extractions";

	private static final String VERSION = "2024-10-17";

	private static final String PROJECT_ID = "test-project-id";

	private static final String SPACE_ID = "test-space-id";

	private static final String API_KEY = "test-api-key";

	private static final String COS_ENDPOINT = "https://s3.us-south.cloud-object-storage.appdomain.cloud";

	private static final String BUCKET = "test-bucket";

	private static final String STORAGE_RESPONSE = """
			{
			  "metadata": { "id": "test-space-id" },
			  "entity": {
			    "name": "test space",
			    "storage": {
			      "type": "bmcos_object_storage",
			      "properties": {
			        "bucket_name": "test-bucket",
			        "endpoint_url": "https://s3.us-south.cloud-object-storage.appdomain.cloud/"
			      }
			    }
			  }
			}
			""";

	private RestClient.Builder restClientBuilder;

	private MockRestServiceServer mockServer;

	private ResponseErrorHandler errorHandler;

	private WatsonxAiTextExtractionApi textExtractionApi;

	@BeforeEach
	void setUp() {
		this.restClientBuilder = RestClient.builder();
		this.mockServer = MockRestServiceServer.bindTo(this.restClientBuilder).build();

		this.errorHandler = response -> {
			HttpStatus.Series series = HttpStatus.Series.resolve(response.getStatusCode().value());
			return series == HttpStatus.Series.CLIENT_ERROR || series == HttpStatus.Series.SERVER_ERROR;
		};

		this.textExtractionApi = new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION, PROJECT_ID,
				SPACE_ID, API_KEY, this.restClientBuilder, this.errorHandler);
	}

	private WatsonxAiTextExtractionApi spaceOnlyApi() {
		return new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION, null, SPACE_ID, API_KEY,
				this.restClientBuilder, this.errorHandler);
	}

	@Test
	void extractSendsApiParameterNamesTest() {
		String submittedResponse = """
				{
				  "metadata": {
				    "id": "0022b23f-88c8-4f02-9c4e-127047d37613",
				    "created_at": "2026-10-09T08:15:22.182Z",
				    "space_id": "test-space-id"
				  },
				  "entity": {
				    "document_reference": { "type": "container", "location": { "path": "test.pdf" } },
				    "results_reference": { "type": "container", "location": { "path": "test.md" } },
				    "parameters": { "requested_outputs": ["md"], "mode": "standard", "languages": ["latn"] },
				    "results": { "status": "submitted", "number_pages_processed": 0 }
				  }
				}
				""";

		this.mockServer.expect(requestTo(BASE_URL + TEXT_EXTRACTION_ENDPOINT + "?version=" + VERSION))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))
			.andExpect(content().json("""
					{
					  "project_id": "test-project-id",
					  "space_id": "test-space-id",
					  "document_reference": { "type": "container", "location": { "path": "test.pdf" } },
					  "results_reference": { "type": "container", "location": { "path": "test.md" } },
					  "parameters": {
					    "requested_outputs": ["md"],
					    "mode": "standard",
					    "ocr_mode": "enabled",
					    "languages": ["en"]
					  }
					}
					""", true))
			.andRespond(withSuccess(submittedResponse, MediaType.APPLICATION_JSON));

		WatsonxAiTextExtractionRequest request = WatsonxAiTextExtractionRequest.builder()
			.documentReference(WatsonxAiTextExtractionRequest.DocumentReference.ofContainer("test.pdf"))
			.resultsReference(WatsonxAiTextExtractionRequest.DocumentReference.ofContainer("test.md"))
			.parameters(new WatsonxAiTextExtractionRequest.ExtractionParameters(List.of("md"), "standard", "enabled",
					List.of("en")))
			.build();

		ResponseEntity<WatsonxAiTextExtractionResponse> response = this.textExtractionApi.extract(request);

		assertNotNull(response.getBody());
		assertEquals("0022b23f-88c8-4f02-9c4e-127047d37613", response.getBody().getId());
		assertEquals("submitted", response.getBody().getStatus());
		assertEquals(0, response.getBody().getNumberPagesProcessed());

		this.mockServer.verify();
	}

	@Test
	void extractWithResourceIsRejectedTest() {
		ByteArrayResource resource = new ByteArrayResource("content".getBytes(StandardCharsets.UTF_8));
		WatsonxAiTextExtractionRequest request = WatsonxAiTextExtractionRequest.builder().resource(resource).build();

		assertThrows(IllegalArgumentException.class, () -> this.textExtractionApi.extract(request));

		this.mockServer.verify();
	}

	@Test
	void getCompletedExtractionTest() {
		String completedResponse = """
				{
				  "metadata": {
				    "id": "61ffa24a-84de-4cce-9470-c4ade1697352",
				    "created_at": "2026-10-09T08:22:41.120Z",
				    "modified_at": "2026-10-09T08:22:50.877Z",
				    "space_id": "test-space-id"
				  },
				  "entity": {
				    "results": { "status": "completed", "number_pages_processed": 1, "completed_at": "2026-10-09T08:22:50.877Z" }
				  }
				}
				""";

		this.mockServer
			.expect(requestTo(BASE_URL + TEXT_EXTRACTION_ENDPOINT + "/extraction-789?version=" + VERSION
					+ "&project_id=" + PROJECT_ID + "&space_id=" + SPACE_ID))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess(completedResponse, MediaType.APPLICATION_JSON));

		WatsonxAiTextExtractionResponse response = this.textExtractionApi.getExtraction("extraction-789").getBody();

		assertNotNull(response);
		assertEquals("61ffa24a-84de-4cce-9470-c4ade1697352", response.getId());
		assertEquals("completed", response.getStatus());
		assertEquals(1, response.getNumberPagesProcessed());
		assertNull(response.getError());

		this.mockServer.verify();
	}

	@Test
	void getFailedExtractionTest() {
		String failedResponse = """
				{
				  "metadata": { "id": "extraction-789", "created_at": "2026-10-09T08:15:22.182Z" },
				  "entity": {
				    "results": {
				      "status": "failed",
				      "number_pages_processed": 0,
				      "error": {
				        "code": "file_download_error",
				        "message": "failed to download file, NoSuchKey: The specified key does not exist."
				      }
				    }
				  }
				}
				""";

		this.mockServer
			.expect(requestTo(BASE_URL + TEXT_EXTRACTION_ENDPOINT + "/extraction-789?version=" + VERSION
					+ "&project_id=" + PROJECT_ID + "&space_id=" + SPACE_ID))
			.andRespond(withSuccess(failedResponse, MediaType.APPLICATION_JSON));

		WatsonxAiTextExtractionResponse response = this.textExtractionApi.getExtraction("extraction-789").getBody();

		assertNotNull(response);
		assertEquals("failed", response.getStatus());
		assertEquals("file_download_error", response.getError().code());

		this.mockServer.verify();
	}

	@Test
	void deleteExtractionTest() {
		this.mockServer
			.expect(requestTo(BASE_URL + TEXT_EXTRACTION_ENDPOINT + "/extraction-789?version=" + VERSION
					+ "&hard_delete=true&project_id=" + PROJECT_ID + "&space_id=" + SPACE_ID))
			.andExpect(method(HttpMethod.DELETE))
			.andRespond(withStatus(HttpStatus.NO_CONTENT));

		ResponseEntity<Void> response = this.textExtractionApi.deleteExtraction("extraction-789");

		assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());

		this.mockServer.verify();
	}

	@Test
	void storageFileOperationsUseSpaceStorageTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		String objectUrl = COS_ENDPOINT + "/" + BUCKET + "/spring-ai-text-extraction/abc/my%20report.pdf";

		this.mockServer.expect(ExpectedCount.once(), requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andExpect(method(HttpMethod.GET))
			.andExpect(header(HttpHeaders.AUTHORIZATION, startsWith("Bearer ")))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(objectUrl))
			.andExpect(method(HttpMethod.PUT))
			.andExpect(header(HttpHeaders.AUTHORIZATION, startsWith("Bearer ")))
			.andExpect(content().bytes("pdf bytes".getBytes(StandardCharsets.UTF_8)))
			.andRespond(withSuccess());
		this.mockServer.expect(requestTo(objectUrl))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess("Hello pong\n\n<!-- Page 1 -->", MediaType.TEXT_PLAIN));
		this.mockServer.expect(requestTo(objectUrl))
			.andExpect(method(HttpMethod.DELETE))
			.andRespond(withStatus(HttpStatus.NO_CONTENT));

		String key = "spring-ai-text-extraction/abc/my report.pdf";
		api.uploadFile(key, new ByteArrayResource("pdf bytes".getBytes(StandardCharsets.UTF_8)));
		assertEquals("Hello pong\n\n<!-- Page 1 -->", api.downloadFile(key));
		api.deleteFile(key);

		assertEquals(new WatsonxAiTextExtractionApi.Storage(BUCKET, COS_ENDPOINT), api.getStorage());
		this.mockServer.verify();
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://s3.example.org", "http://s3.us-south.cloud-object-storage.appdomain.cloud",
			"https://s3.us-south.cloud-object-storage.appdomain.cloud.evil.example",
			"https://user@s3.us-south.cloud-object-storage.appdomain.cloud",
			"https://s3.us-south.cloud-object-storage.appdomain.cloud?redirect=evil.example",
			"https://s3.us-south.cloud-object-storage.appdomain.cloud#evil.example" })
	void storageEndpointMustBeTrustedWhenAllowedHostsAreSetTest(String endpoint) {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setAllowedStorageHosts(Set.of());
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, endpoint), MediaType.APPLICATION_JSON));

		assertThrows(IllegalStateException.class, () -> api.downloadFile("report.md"));
		this.mockServer.verify();
	}

	// Applications that use another storage host must keep working after an upgrade
	@ParameterizedTest
	@ValueSource(strings = { "https://s3.example.org", "http://minio.internal:9000" })
	void unknownStorageHostIsUsedWithAWarningByDefaultTest(String endpoint, CapturedOutput output) {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, endpoint), MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(endpoint + "/" + BUCKET + "/report.pdf"))
			.andExpect(method(HttpMethod.PUT))
			.andRespond(withSuccess());
		this.mockServer.expect(requestTo(endpoint + "/" + BUCKET + "/report.md"))
			.andRespond(withSuccess("ok", MediaType.TEXT_PLAIN));

		api.uploadFile("report.pdf", new ByteArrayResource("12345".getBytes(StandardCharsets.UTF_8)));
		assertEquals("ok", api.downloadFile("report.md"));
		this.mockServer.verify();
		assertThat(output).containsOnlyOnce("is not a known HTTPS Cloud Object Storage host");
	}

	@Test
	void allowedHostsApplyToAStorageEndpointAlreadyInUseTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, "https://s3.example.org"),
					MediaType.APPLICATION_JSON));
		assertEquals("https://s3.example.org", api.getStorage().endpointUrl());

		api.setAllowedStorageHosts(Set.of());

		assertThrows(IllegalStateException.class,
				() -> api.uploadFile("report.pdf", new ByteArrayResource("secret".getBytes(StandardCharsets.UTF_8))));
		this.mockServer.verify();
	}

	@Test
	void documentIsNotReadAsAStreamWithoutAnUploadLimitTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/report.pdf"))
			.andExpect(method(HttpMethod.PUT))
			.andExpect(content().string("12345"))
			.andRespond(withSuccess());

		api.uploadFile("report.pdf", new ByteArrayResource("12345".getBytes(StandardCharsets.UTF_8)) {
			@Override
			public InputStream getInputStream() throws IOException {
				throw new IOException("a stream of unknown length needs an extra copy");
			}
		});
		this.mockServer.verify();
	}

	@Test
	void explicitlyAllowedHttpsStorageHostTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setAllowedStorageHosts(Set.of("cos.internal.example"));
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, "https://cos.internal.example/storage"),
					MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo("https://cos.internal.example/storage/" + BUCKET + "/report.md"))
			.andRespond(withSuccess("ok", MediaType.TEXT_PLAIN));

		assertEquals("ok", api.downloadFile("report.md"));
		this.mockServer.verify();
	}

	@Test
	void allowedStorageHostIgnoresCaseTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setAllowedStorageHosts(Set.of("COS.Internal.example"));
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, "https://cos.internal.EXAMPLE"),
					MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo("https://cos.internal.EXAMPLE/" + BUCKET + "/report.md"))
			.andRespond(withSuccess("ok", MediaType.TEXT_PLAIN));

		assertEquals("ok", api.downloadFile("report.md"));
		this.mockServer.verify();
	}

	// Storage serves assembly and docling_doc results as application/json
	@ParameterizedTest
	@ValueSource(
			strings = { "application/json", "text/markdown", "text/html", "text/plain", "application/octet-stream" })
	void downloadReturnsTheRawResultForEveryContentTypeTest(String contentType) {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		String result = "{ \"pages\" : [ ] }";
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/assembly.json"))
			.andRespond(withSuccess(result, MediaType.parseMediaType(contentType)));

		assertEquals(result, api.downloadFile("assembly.json"));
		this.mockServer.verify();
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://s3.private.us-south.cloud-object-storage.appdomain.cloud",
			"https://s3.direct.us.cloud-object-storage.appdomain.cloud",
			"https://s3.dal.us.cloud-object-storage.appdomain.cloud",
			"https://s3.us-south.objectstorage.softlayer.net" })
	void documentedIbmStorageHostsAreAcceptedTest(String endpoint, CapturedOutput output) {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, endpoint), MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(endpoint + "/" + BUCKET + "/report.md"))
			.andRespond(withSuccess("ok", MediaType.TEXT_PLAIN));

		assertEquals("ok", api.downloadFile("report.md"));
		this.mockServer.verify();
		assertThat(output).doesNotContain("is not a known HTTPS Cloud Object Storage host");
	}

	@Test
	void untrustedStorageHostCannotReceiveUploadedDocumentTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setAllowedStorageHosts(Set.of("cos.internal.example"));
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE.replace(COS_ENDPOINT, "https://s3.example.org"),
					MediaType.APPLICATION_JSON));

		assertThrows(IllegalStateException.class,
				() -> api.uploadFile("report.pdf", new ByteArrayResource("secret".getBytes(StandardCharsets.UTF_8))));
		this.mockServer.verify();
	}

	@Test
	void oversizedDocumentIsRejectedBeforeStorageLookupTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setMaxUploadBytes(4);

		assertThrows(IllegalArgumentException.class,
				() -> api.uploadFile("report.pdf", new ByteArrayResource("12345".getBytes(StandardCharsets.UTF_8))));
		this.mockServer.verify();
	}

	@Test
	void documentAndResultAtTheSizeLimitAreAcceptedTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setMaxUploadBytes(5);
		api.setMaxDownloadBytes(5);
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/report.pdf"))
			.andExpect(method(HttpMethod.PUT))
			.andRespond(withSuccess());
		this.mockServer.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/report.md"))
			.andRespond(withSuccess("12345", MediaType.TEXT_PLAIN));

		api.uploadFile("report.pdf", new ByteArrayResource("12345".getBytes(StandardCharsets.UTF_8)));
		assertEquals("12345", api.downloadFile("report.md"));
		this.mockServer.verify();
	}

	@Test
	void oversizedResultIsRejectedWhileReadingTest() {
		WatsonxAiTextExtractionApi api = spaceOnlyApi();
		api.setMaxDownloadBytes(4);
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		this.mockServer.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/report.md"))
			.andRespond(withSuccess("12345", MediaType.TEXT_PLAIN));

		assertThrows(IllegalArgumentException.class, () -> api.downloadFile("report.md"));
		this.mockServer.verify();
	}

	// Closing the response of the JDK client reads the rest of it, which here never comes
	@Test
	void oversizedResultIsRejectedWithoutWaitingForTheRestTest() throws IOException {
		CountDownLatch rejected = new CountDownLatch(1);
		HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, 1000);
			exchange.getResponseBody().write("12345".getBytes(StandardCharsets.UTF_8));
			exchange.getResponseBody().flush();
			try {
				rejected.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		server.createContext("/v2/spaces/", exchange -> {
			byte[] storage = STORAGE_RESPONSE.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
			exchange.sendResponseHeaders(200, storage.length);
			exchange.getResponseBody().write(storage);
			exchange.close();
		});
		server.start();
		try {
			JdkClientHttpRequestFactory jdkClient = new JdkClientHttpRequestFactory();
			RestClient.Builder builder = RestClient.builder()
				.requestFactory((uri, httpMethod) -> jdkClient.createRequest(
						URI.create("http://localhost:" + server.getAddress().getPort() + uri.getPath()), httpMethod));
			WatsonxAiTextExtractionApi api = new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION,
					null, SPACE_ID, API_KEY, builder, this.errorHandler);
			api.setMaxDownloadBytes(4);

			assertTimeoutPreemptively(Duration.ofSeconds(10),
					() -> assertThrows(IllegalArgumentException.class, () -> api.downloadFile("report.md")));
		}
		finally {
			rejected.countDown();
			server.stop(0);
		}
	}

	@Test
	void downloadPreservesConfiguredErrorHandlingTest() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		ResponseErrorHandler onlyServerErrors = response -> response.getStatusCode().is5xxServerError();
		WatsonxAiTextExtractionApi api = new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION,
				null, SPACE_ID, API_KEY, builder, onlyServerErrors);
		server.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		server.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/report.md"))
			.andRespond(withStatus(HttpStatus.FORBIDDEN));

		assertThrows(HttpClientErrorException.Forbidden.class, () -> api.downloadFile("report.md"));
		server.verify();
	}

	@Test
	void downloadUsesConfiguredErrorHandlerTest() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		ResponseErrorHandler customHandler = new ResponseErrorHandler() {
			@Override
			public boolean hasError(ClientHttpResponse response) throws IOException {
				return response.getStatusCode().is4xxClientError();
			}

			@Override
			public void handleError(URI url, HttpMethod method, ClientHttpResponse response) {
				throw new IllegalStateException("custom storage error");
			}
		};
		WatsonxAiTextExtractionApi api = new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION,
				null, SPACE_ID, API_KEY, builder, customHandler);
		server.expect(requestTo(DATAPLATFORM_URL + "/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));
		server.expect(requestTo(COS_ENDPOINT + "/" + BUCKET + "/report.md"))
			.andRespond(withStatus(HttpStatus.FORBIDDEN));

		assertEquals("custom storage error",
				assertThrows(IllegalStateException.class, () -> api.downloadFile("report.md")).getMessage());
		server.verify();
	}

	@Test
	void blankProjectIdIsNotSentTest() {
		WatsonxAiTextExtractionApi api = new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION, "",
				SPACE_ID, API_KEY, this.restClientBuilder, this.errorHandler);

		this.mockServer
			.expect(requestTo(BASE_URL + TEXT_EXTRACTION_ENDPOINT + "/extraction-789?version=" + VERSION + "&space_id="
					+ SPACE_ID))
			.andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

		api.getExtraction("extraction-789");

		this.mockServer.verify();
	}

	@Test
	void storageOfProjectIsPreferredTest() {
		this.mockServer.expect(requestTo(DATAPLATFORM_URL + "/v2/projects/" + PROJECT_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));

		assertEquals(BUCKET, this.textExtractionApi.getStorage().bucketName());

		this.mockServer.verify();
	}

	@Test
	void customDataplatformUrlTest() {
		WatsonxAiTextExtractionApi api = new WatsonxAiTextExtractionApi(BASE_URL, TEXT_EXTRACTION_ENDPOINT, VERSION,
				null, SPACE_ID, API_KEY, "https://dataplatform.example.com/", this.restClientBuilder,
				this.errorHandler);

		this.mockServer.expect(requestTo("https://dataplatform.example.com/v2/spaces/" + SPACE_ID))
			.andRespond(withSuccess(STORAGE_RESPONSE, MediaType.APPLICATION_JSON));

		assertEquals(BUCKET, api.getStorage().bucketName());

		this.mockServer.verify();
	}

	@Test
	void dataplatformUrlIsDerivedFromRegionTest() {
		assertEquals("https://api.dataplatform.cloud.ibm.com",
				WatsonxAiTextExtractionApi.dataplatformUrlFor("https://us-south.ml.cloud.ibm.com"));
		assertEquals("https://api.eu-de.dataplatform.cloud.ibm.com",
				WatsonxAiTextExtractionApi.dataplatformUrlFor("https://eu-de.ml.cloud.ibm.com/"));
		assertEquals("https://api.jp-tok.dataplatform.cloud.ibm.com",
				WatsonxAiTextExtractionApi.dataplatformUrlFor("https://jp-tok.ml.cloud.ibm.com"));
		assertEquals("https://api.au-syd.dai.cloud.ibm.com",
				WatsonxAiTextExtractionApi.dataplatformUrlFor("https://au-syd.ml.cloud.ibm.com"));
		assertNull(WatsonxAiTextExtractionApi.dataplatformUrlFor("https://cpd.example.com"));
	}

}
