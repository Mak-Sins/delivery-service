package com.foodordering.deliveryservice.service;

import java.util.List;
import java.util.Objects;

import com.foodordering.deliveryservice.api.CourierSnapshotResponse;
import com.foodordering.deliveryservice.api.CourierSnapshotResponse.ActiveAssignmentSnapshot;
import com.foodordering.deliveryservice.api.CourierSnapshotResponse.DriverSnapshot;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CourierSnapshotService {

	private final MongoTemplate mongoTemplate;
	private final TransactionTemplate transactionTemplate;

	public CourierSnapshotService(
			MongoTemplate mongoTemplate,
			PlatformTransactionManager transactionManager) {
		this.mongoTemplate = mongoTemplate;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.transactionTemplate.setReadOnly(true);
	}

	public CourierSnapshotResponse getSnapshot() {
		return Objects.requireNonNull(transactionTemplate.execute(status -> {
			List<DriverSnapshot> drivers = mongoTemplate.find(
							new Query().with(Sort.by(Sort.Direction.ASC, "_id")),
							DriverDocument.class)
					.stream()
					.map(driver -> new DriverSnapshot(
							driver.id(),
							driver.city(),
							driver.state(),
							driver.stateVersion(),
							driver.stateChangedAt(),
							driver.nextTransitionAt(),
							driver.activeAssignmentId()))
					.toList();

			List<ActiveAssignmentSnapshot> activeAssignments = mongoTemplate.find(
							Query.query(Criteria.where("status").is(DeliveryStatus.ASSIGNED))
									.with(Sort.by(Sort.Direction.ASC, "_id")),
							DeliveryDocument.class)
					.stream()
					.map(CourierSnapshotService::toActiveAssignmentSnapshot)
					.toList();

			return new CourierSnapshotResponse(drivers, activeAssignments);
		}));
	}

	private static ActiveAssignmentSnapshot toActiveAssignmentSnapshot(DeliveryDocument delivery) {
		if (delivery.assignmentId() == null
				|| delivery.assignedDriverId() == null
				|| delivery.completionDueAt() == null) {
			throw new IllegalStateException(
					"Assigned delivery " + delivery.orderId() + " is missing its assignment or completion deadline.");
		}
		return new ActiveAssignmentSnapshot(
				delivery.assignmentId(),
				delivery.orderId(),
				delivery.assignedDriverId(),
				delivery.completionDueAt());
	}
}
