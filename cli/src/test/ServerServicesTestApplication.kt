package cli

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.domain.EntityScan
import org.springframework.data.jpa.repository.config.EnableJpaRepositories

/**
 * The server's services, repositories and entities over the test database, without its web
 * layer: for tests that need real transactions, such as the course.yml sync.
 */
@SpringBootApplication(scanBasePackages = ["com.cs30.server.service"])
@EntityScan("com.cs30.server.models")
@EnableJpaRepositories("com.cs30.server.repository")
class ServerServicesTestApplication
