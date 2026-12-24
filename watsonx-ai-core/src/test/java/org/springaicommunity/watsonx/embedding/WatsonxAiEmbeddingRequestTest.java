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

package org.springaicommunity.watsonx.embedding;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.util.JsonHelper;

import static org.assertj.core.api.Assertions.assertThat;

class WatsonxAiEmbeddingRequestTest {

	@Test
	void toBuilderPreservesTheSpaceWhenChangingInputs() {
		var request = WatsonxAiEmbeddingRequest.builder()
			.model("test/model")
			.spaceId("space-1")
			.inputs(List.of("a"))
			.build();

		var copy = request.toBuilder().inputs(List.of("b")).build();

		var json = new JsonHelper();
		assertThat(json.fromJsonToMap(json.toJson(copy))).containsEntry("space_id", "space-1")
			.containsEntry("inputs", List.of("b"))
			.doesNotContainKey("project_id");
	}

}
