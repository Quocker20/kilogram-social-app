package com.kilogram.backendcore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** Needs a reachable MySQL (DB_HOST, DB_PORT, ... in the environment); skipped otherwise so offline builds stay green. */
@EnabledIfEnvironmentVariable(named = "DB_HOST", matches = ".+")
@ActiveProfiles("test")
@SpringBootTest
class BackendCoreApplicationTests {

    @Test
    void contextLoads() {
    }

}
