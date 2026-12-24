package dev.lifestyle.identity;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** "Delete with data" reaches the product services' data too (today food-service); no message broker yet (E7). */
@Component
class ProductData {

	private final RestClient food;

	// Without FOOD_SERVICE_URL (a cluster without food-service) there is nothing to delete there.
	ProductData(@Value("${food.url:}") String url, @Value("${food.internal-key:}") String key) {
		this.food = url.isBlank() ? null : RestClient.builder().baseUrl(url).defaultHeader("X-Internal-Key", key).build();
	}

	void delete(UUID identityId) {
		if (food != null) {
			food.delete().uri("/internal/identities/{id}", identityId).retrieve().toBodilessEntity();
		}
	}

}
