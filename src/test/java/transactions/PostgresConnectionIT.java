package transactions;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PostgresConnectionIT {

  private final JdbcTemplate jdbcTemplate;

  @Autowired
  PostgresConnectionIT(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Test
  void contextConnectsToPostgres18() {
    String serverVersion = jdbcTemplate.queryForObject("SHOW server_version", String.class);

    assertThat(serverVersion).startsWith("18.7");
  }
}
