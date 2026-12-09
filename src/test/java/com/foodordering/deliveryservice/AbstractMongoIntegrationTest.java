package com.foodordering.deliveryservice;

import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

public abstract class AbstractMongoIntegrationTest {

	static final MongoDBContainer MONGODB = new MongoDBContainer(DockerImageName.parse("mongo:8.0")).withReplicaSet();

	static {
		MONGODB.start();
	}
}
