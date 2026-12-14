package com.kilogram.backendcore.repository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Boots the JPA slice WITHOUT a database connection (no JDBC metadata access, lazy pool, fixed MySQL dialect).
 * Spring Data validates every @Query (JPQL) while creating the repository proxies, so a typo in any
 * repository query fails this test even when no MySQL is available. Native queries are not parsed here;
 * they are exercised by the IT_MYSQL-gated integration tests.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:1/none",
        "spring.datasource.username=none",
        "spring.datasource.password=none",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.show-sql=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED) // no DB: do not open a transaction
class RepositoryQueryParsingTest {

    @Autowired LikeRepository likeRepository;
    @Autowired FollowRepository followRepository;
    @Autowired PostRepository postRepository;
    @Autowired UserRepository userRepository;

    @Test
    void allRepositoryQueriesAreValid() {
        assertNotNull(likeRepository);
        assertNotNull(followRepository);
        assertNotNull(postRepository);
        assertNotNull(userRepository);
    }
}
