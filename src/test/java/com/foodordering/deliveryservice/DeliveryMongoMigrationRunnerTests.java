package com.foodordering.deliveryservice;

import com.foodordering.deliveryservice.persistence.DeliveryMongoMigrationRunner;
import com.foodordering.deliveryservice.persistence.DeliveryMongoMigrationService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeliveryMongoMigrationRunnerTests {

	@Test
	void invokesTheMigrationServiceWhenTheMigrationProfileIsActive() throws Exception {
		DeliveryMongoMigrationService migrationService = mock(DeliveryMongoMigrationService.class);
		when(migrationService.migrate()).thenReturn(
				new DeliveryMongoMigrationService.MigrationSummary(1, 2, 3, 4));
		StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
		beanFactory.addBean("deliveryMongoMigrationService", migrationService);
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("migration");
		DeliveryMongoMigrationRunner runner = new DeliveryMongoMigrationRunner(
				beanFactory.getBeanProvider(DeliveryMongoMigrationService.class),
				environment);

		runner.run(new DefaultApplicationArguments(new String[0]));

		verify(migrationService).migrate();
	}

	@Test
	void refusesToRunWithoutTheMigrationProfile() {
		StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("test");
		DeliveryMongoMigrationRunner runner = new DeliveryMongoMigrationRunner(
				beanFactory.getBeanProvider(DeliveryMongoMigrationService.class),
				environment);

		assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments(new String[0])))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("requires the Spring 'migration' profile");
	}
}
