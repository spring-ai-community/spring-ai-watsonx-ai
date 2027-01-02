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

package org.springaicommunity.watsonx.generation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link WatsonxAiDeploymentGenerationOptions}.
 *
 * @author Ana Katrina Inguengan
 */
class WatsonxAiDeploymentGenerationOptionsTest {

	// merge() took the caller's list, copy() and build() copy it: a list the caller
	// changed afterwards changed the merged options too
	@Test
	void mergeCopiesTheStopSequencesOfTheCallOptions() {
		List<String> stopSequences = new ArrayList<>(List.of("END"));
		WatsonxAiDeploymentGenerationOptions callOptions = new WatsonxAiDeploymentGenerationOptions();
		callOptions.setStopSequences(stopSequences);

		WatsonxAiDeploymentGenerationOptions merged = new WatsonxAiDeploymentGenerationOptions().merge(callOptions);
		stopSequences.add("STOP");

		assertThat(merged.getStopSequences()).containsExactly("END");
	}

	@Test
	void mergeKeepsTheDefaultStopSequencesWhenTheCallSetsNone() {
		WatsonxAiDeploymentGenerationOptions defaults = WatsonxAiDeploymentGenerationOptions.builder()
			.stopSequences(List.of("END"))
			.build();

		WatsonxAiDeploymentGenerationOptions merged = defaults.merge(new WatsonxAiDeploymentGenerationOptions());

		assertThat(merged.getStopSequences()).containsExactly("END");
	}

	@Test
	void callOptionsTakePrecedenceAndUnsetOnesAreKept() {
		WatsonxAiDeploymentGenerationOptions defaults = WatsonxAiDeploymentGenerationOptions.builder()
			.deploymentId("default-deployment")
			.maxNewTokens(50)
			.temperature(0.5)
			.build();
		WatsonxAiDeploymentGenerationOptions callOptions = WatsonxAiDeploymentGenerationOptions.builder()
			.maxNewTokens(5)
			.build();

		WatsonxAiDeploymentGenerationOptions merged = defaults.merge(callOptions);

		assertThat(merged.getDeploymentId()).isEqualTo("default-deployment");
		assertThat(merged.getMaxNewTokens()).isEqualTo(5);
		assertThat(merged.getTemperature()).isEqualTo(0.5);
	}

}
