package com.foodordering.deliveryservice.service;

import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DeliveryAssignmentService {

	private static final int MAX_TRANSACTION_ATTEMPTS = 5;
	private static final long MIN_COMPLETION_SECONDS = 15;
	private static final long MAX_COMPLETION_SECONDS = 40;

	private final DeliveryJdbcRepository repository;
	private final TransactionTemplate transactionTemplate;

	public DeliveryAssignmentService(
			DeliveryJdbcRepository repository,
			PlatformTransactionManager transactionManager) {
		this.repository = repository;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public boolean assignNextPendingDelivery(String city) {
		for (int attempt = 1; attempt <= MAX_TRANSACTION_ATTEMPTS; attempt++) {
			try {
				return Boolean.TRUE.equals(
						transactionTemplate.execute(status -> assignWithinTransaction(city)));
			} catch (AssignmentRaceException exception) {
				if (attempt == MAX_TRANSACTION_ATTEMPTS) {
					throw new TransientDataAccessResourceException(
							"Could not assign a pending delivery after concurrent state changes.",
							exception);
				}
			} catch (DataAccessException exception) {
				if (!isTransientTransactionFailure(exception) || attempt == MAX_TRANSACTION_ATTEMPTS) {
					throw exception;
				}
			}
		}

		throw new IllegalStateException("Delivery assignment retry loop exited unexpectedly.");
	}

	private boolean assignWithinTransaction(String city) {
		DeliveryDocument pendingDelivery = repository.findPendingDeliveryForUpdate(city);
		if (pendingDelivery == null) {
			return false;
		}

		Instant assignedAt = Instant.now();
		Instant completionDueAt = assignedAt.plusSeconds(
				ThreadLocalRandom.current().nextLong(MIN_COMPLETION_SECONDS, MAX_COMPLETION_SECONDS + 1));
		String assignmentId = UUID.randomUUID().toString();
		DriverDocument driver = repository.findAvailableDriverForUpdate(city);
		if (driver == null) {
			return false;
		}

		if (repository.assignDriver(driver.id(), assignmentId, assignedAt, completionDueAt) != 1
				|| repository.assignDelivery(
						pendingDelivery.id(),
						assignmentId,
						assignedAt,
						driver.id(),
						completionDueAt) != 1) {
			throw new AssignmentRaceException();
		}

		repository.insertDispatch(new SimulatorDispatchDocument(
				assignmentId,
				pendingDelivery.orderId(),
				driver.id(),
				completionDueAt,
				SimulatorDispatchStatus.PENDING,
				0,
				assignedAt,
				null,
				null,
				assignedAt,
				assignedAt,
				null,
				null));

		return true;
	}

	private static boolean isTransientTransactionFailure(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException sqlException
					&& ("40001".equals(sqlException.getSQLState())
							|| "40P01".equals(sqlException.getSQLState()))) {
				return true;
			}
		}
		return false;
	}

	private static final class AssignmentRaceException extends RuntimeException {
	}
}
