package com.foodordering.deliveryservice.persistence;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

@Component
public class DriverSeeder implements ApplicationRunner {

	private static final List<String> CITIES = List.of(
			"Beograd",
			"Novi Sad",
			"Niš",
			"Kragujevac",
			"Subotica");

	private final MongoTemplate mongoTemplate;

	public DriverSeeder(MongoTemplate mongoTemplate) {
		this.mongoTemplate = mongoTemplate;
	}

	@Override
	public void run(ApplicationArguments args) {
		Instant now = Instant.now();
		for (int index = 0; index < 20; index++) {
			String driverId = "driver-%02d".formatted(index + 1);
			String city = CITIES.get(index / 4);
			Instant firstTransitionAt = now.plusSeconds(ThreadLocalRandom.current().nextLong(15, 61));

			Update initialState = new Update()
					.setOnInsert("city", city)
					.setOnInsert("state", DriverState.RED)
					.setOnInsert("stateVersion", 0L)
					.setOnInsert("stateChangedAt", now)
					.setOnInsert("nextTransitionAt", firstTransitionAt);
			mongoTemplate.upsert(
					Query.query(Criteria.where("_id").is(driverId)),
					initialState,
					DriverDocument.class);
		}
	}
}
