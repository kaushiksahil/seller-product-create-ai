package com.learn.catalog;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.mongodb.config.EnableMongoAuditing;

/**
 * Main entry point for the AI Product Catalog application.
 *
 * <p>Annotations explained:
 * <ul>
 *   <li>{@code @SpringBootApplication} — shorthand for three annotations:
 *       <ul>
 *         <li>{@code @Configuration} — this class can declare @Bean methods</li>
 *         <li>{@code @EnableAutoConfiguration} — Spring Boot auto-wires MongoDB,
 *             Elasticsearch, and OpenAI based on the dependencies in pom.xml
 *             and the properties in application.yml</li>
 *         <li>{@code @ComponentScan} — scans all classes under {@code com.learn.catalog}
 *             for @Component, @Repository, @Service, @Controller, etc.</li>
 *       </ul>
 *   </li>
 *   <li>{@code @EnableMongoAuditing} — activates Spring Data MongoDB's auditing
 *       infrastructure. This is what makes {@code @CreatedDate} and
 *       {@code @LastModifiedDate} on {@link com.learn.catalog.model.Product}
 *       automatically populate when documents are saved or updated.</li>
 * </ul>
 */
@SpringBootApplication
@EnableMongoAuditing
public class CatalogApplication {

    public static void main(String[] args) {
        SpringApplication.run(CatalogApplication.class, args);
    }
}
