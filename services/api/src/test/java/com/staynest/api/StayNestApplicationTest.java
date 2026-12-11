package com.staynest.api;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.boot.SpringApplication;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

/**
 * The entry point itself: main() must delegate to SpringApplication.run
 * with this class and the process args. The static is mocked so no real
 * context/web server boots (full boot is exercised by every IT).
 */
class StayNestApplicationTest {

    @Test
    void mainDelegatesToSpringApplicationRun() {
        String[] args = {"--server.port=0"};
        try (MockedStatic<SpringApplication> mocked = Mockito.mockStatic(SpringApplication.class)) {
            StayNestApplication.main(args);

            mocked.verify(() -> SpringApplication.run(eq(StayNestApplication.class), any(String[].class)));
        }
    }
}
