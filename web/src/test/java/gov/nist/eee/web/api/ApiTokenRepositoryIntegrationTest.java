package gov.nist.eee.web.api;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.sql.init.mode=never"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = ApiTokenRepositoryIntegrationTest.Application.class)
@Testcontainers
@ActiveProfiles("repository-integration-test")
class ApiTokenRepositoryIntegrationTest {
    @Configuration
    @Profile("repository-integration-test")
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = ApiToken.class)
    @EnableJpaRepositories(basePackageClasses = ApiTokenRepository.class)
    static class Application {}

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("web_test")
            .withUsername("dummy")
            .withPassword("dummy")
            .withInitScript("api-token-schema.sql");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    ApiTokenRepository repository;

    @Autowired
    EntityManager entityManager;

    private ApiToken token(String prefix, String username) {
        return new ApiToken("hash-" + prefix, username, prefix, "test token",
                LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123456000),
                LocalDateTime.of(2030, 2, 3, 4, 5, 6, 654321000), false);
    }

    @Test
    void existingSchemaSupportsCompositeIdAndTimestampRoundTrips() {
        var token = token("first", "alice");
        repository.saveAndFlush(token);
        entityManager.clear();
        var loaded = repository.findById(new ApiTokenId(token.getToken(), "alice")).orElseThrow();
        assertEquals(token, loaded);
        assertEquals(token.getCreated(), loaded.getCreated());
        assertEquals(token.getExpiry(), loaded.getExpiry());
        assertEquals("test token", loaded.getName());
        assertTrue(repository.existsByPrefix("first"));
        assertEquals("alice", repository.getByPrefix("first").getUsername());
    }

    @Test
    void listRevokeAndDeleteQueriesRemainUserScoped() {
        repository.saveAndFlush(token("alice-first", "alice"));
        repository.saveAndFlush(token("alice-second", "alice"));
        repository.saveAndFlush(token("bob-first", "bob"));
        assertEquals(2, repository.findByUsername("alice").size());
        repository.revoke("alice-first", "bob");
        assertFalse(repository.getByPrefix("alice-first").isRevoked());
        repository.revoke("alice-first", "alice");
        assertTrue(repository.getByPrefix("alice-first").isRevoked());
        repository.deleteByPrefixAndUsername("alice-first", "bob");
        assertTrue(repository.existsByPrefix("alice-first"));
        repository.deleteByPrefixAndUsername("alice-first", "alice");
        assertFalse(repository.existsByPrefix("alice-first"));
        repository.deleteAllByUsername("alice");
        assertTrue(repository.findByUsername("alice").isEmpty());
        assertEquals(1, repository.findByUsername("bob").size());
    }

    @Test
    void tokenPrefixUniquenessIsEnforcedByPostgres() {
        repository.saveAndFlush(token("duplicate", "alice"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> repository.saveAndFlush(token("duplicate", "bob")));
    }

    @Test
    void nonExpiringTokensRoundTripWithoutInventingAnExpiry() {
        repository.saveAndFlush(new ApiToken("hash", "alice", "permanent", "permanent",
                LocalDateTime.of(2026, 1, 2, 3, 4, 5), null, false));
        entityManager.clear();
        assertNull(repository.getByPrefix("permanent").getExpiry());
        assertFalse(repository.getByPrefix("permanent").isRevoked());
    }
}
