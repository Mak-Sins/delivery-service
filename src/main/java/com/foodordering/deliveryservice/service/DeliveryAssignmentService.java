package com.foodordering.deliveryservice.service;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import com.foodordering.deliveryservice.observability.DeliveryMetrics;
import com.foodordering.deliveryservice.observability.DeliveryMetrics.AssignmentOutcome;
import com.foodordering.deliveryservice.observability.DeliveryMetrics.DbOperation;
import com.foodordering.deliveryservice.observability.DeliveryMetrics.DbQueryOutcome;
import com.foodordering.deliveryservice.observability.DeliveryMetrics.DriverSelectionOutcome;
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
	private final DeliveryMetrics metrics;
	private final TransactionTemplate transactionTemplate;

	public DeliveryAssignmentService(
			DeliveryJdbcRepository repository,
			DeliveryMetrics metrics,
			PlatformTransactionManager transactionManager) {
		this.repository = repository;
		this.metrics = metrics;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public boolean assignNextPendingDelivery(String city) {
		long startedAt = System.nanoTime();
		AssignmentOutcome outcome = AssignmentOutcome.ERROR;
		try {
			for (int attempt = 1; attempt <= MAX_TRANSACTION_ATTEMPTS; attempt++) {
				try {
					AssignmentResult result = transactionTemplate.execute(
							status -> assignWithinTransaction(city));
					if (result == null) {
						throw new IllegalStateException("Delivery assignment transaction returned no result.");
					}

					outcome = result.outcome();
					if (result.outcome() == AssignmentOutcome.ASSIGNED) {
						metrics.recordWaitingTime(result.waitingTime());
						return true;
					}
					return false;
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
		} finally {
			metrics.recordAssignmentDuration(
					Duration.ofNanos(System.nanoTime() - startedAt),
					outcome);
		}
	}

	private AssignmentResult assignWithinTransaction(String city) {
		DeliveryDocument pendingDelivery = recordDbQuery(
				DbOperation.FIND_PENDING_DELIVERY,
				() -> repository.findPendingDeliveryForUpdate(city));
		if (pendingDelivery == null) {
			return AssignmentResult.noPendingDelivery();
		}

		Instant assignedAt = Instant.now();
		Instant completionDueAt = assignedAt.plusSeconds(
				ThreadLocalRandom.current().nextLong(MIN_COMPLETION_SECONDS, MAX_COMPLETION_SECONDS + 1));
		String assignmentId = UUID.randomUUID().toString();
		DriverDocument driver = findAvailableDriver(city);
		if (driver == null) {
			return AssignmentResult.noAvailableDriver();
		}

		if (recordDbQuery(
				DbOperation.ASSIGN_DRIVER,
				() -> repository.assignDriver(driver.id(), assignmentId, assignedAt, completionDueAt)) != 1
				|| recordDbQuery(
						DbOperation.ASSIGN_DELIVERY,
						() -> repository.assignDelivery(
								pendingDelivery.id(),
								assignmentId,
								assignedAt,
								driver.id(),
								completionDueAt)) != 1) {
			throw new AssignmentRaceException();
		}

		recordDbQuery(
				DbOperation.INSERT_DISPATCH,
				() -> repository.insertDispatch(new SimulatorDispatchDocument(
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
						null)));

		return AssignmentResult.assigned(Duration.between(
				pendingDelivery.requestedAt(),
				assignedAt));
	}

	private DriverDocument findAvailableDriver(String city) {
		long startedAt = System.nanoTime();
		DriverSelectionOutcome outcome = DriverSelectionOutcome.ERROR;
		try {
			DriverDocument driver = recordDbQuery(
					DbOperation.FIND_AVAILABLE_DRIVER,
					() -> repository.findAvailableDriverForUpdate(city));
			outcome = driver == null
					? DriverSelectionOutcome.NO_AVAILABLE_DRIVER
					: DriverSelectionOutcome.SELECTED;
			return driver;
		} finally {
			metrics.recordDriverSelectionDuration(
					Duration.ofNanos(System.nanoTime() - startedAt),
					outcome);
		}
	}

	private <T> T recordDbQuery(DbOperation operation, Supplier<T> query) {
		long startedAt = System.nanoTime();
		DbQueryOutcome outcome = DbQueryOutcome.ERROR;
		try {
			T result = query.get();
			outcome = DbQueryOutcome.SUCCESS;
			return result;
		} finally {
			metrics.recordDbQueryDuration(
					Duration.ofNanos(System.nanoTime() - startedAt),
					operation,
					outcome);
		}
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

	private record AssignmentResult(AssignmentOutcome outcome, Duration waitingTime) {

		private static AssignmentResult assigned(Duration waitingTime) {
			return new AssignmentResult(AssignmentOutcome.ASSIGNED, waitingTime);
		}

		private static AssignmentResult noPendingDelivery() {
			return new AssignmentResult(AssignmentOutcome.NO_PENDING_DELIVERY, null);
		}

		private static AssignmentResult noAvailableDriver() {
			return new AssignmentResult(AssignmentOutcome.NO_AVAILABLE_DRIVER, null);
		}
	}
}
