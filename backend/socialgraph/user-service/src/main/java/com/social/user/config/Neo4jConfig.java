package com.social.user.config;

import jakarta.persistence.EntityManagerFactory;
import org.neo4j.driver.Driver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.neo4j.core.DatabaseSelectionProvider;
import org.springframework.data.neo4j.core.transaction.Neo4jTransactionManager;
import org.springframework.data.neo4j.repository.config.EnableNeo4jRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * JPA (Postgres) and Neo4j are used side by side, so each needs its own transaction manager.
 * Otherwise Spring Boot only creates the JPA one and Neo4j repositories fail with an NPE.
 */
@Configuration
@EnableNeo4jRepositories(basePackages = "com.social.user.repository",
    transactionManagerRef = "neo4jTransactionManager")
public class Neo4jConfig {

  @Bean
  @Primary
  public PlatformTransactionManager transactionManager(EntityManagerFactory emf) {
    return new JpaTransactionManager(emf);
  }

  @Bean
  public Neo4jTransactionManager neo4jTransactionManager(Driver driver, DatabaseSelectionProvider provider) {
    return Neo4jTransactionManager.with(driver).withDatabaseSelectionProvider(provider).build();
  }
}
