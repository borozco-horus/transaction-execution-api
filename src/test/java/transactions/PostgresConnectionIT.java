package transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PostgresConnectionIT {

  private final JdbcTemplate jdbcTemplate;
  private final DataSource dataSource;

  @Autowired
  PostgresConnectionIT(JdbcTemplate jdbcTemplate, DataSource dataSource) {
    this.jdbcTemplate = jdbcTemplate;
    this.dataSource = dataSource;
  }

  @Test
  void contextConnectsToPostgres18() {
    String serverVersion = jdbcTemplate.queryForObject("SHOW server_version", String.class);

    assertThat(serverVersion).startsWith("18.7");
  }

  @Test
  void poolWaitsAtMostTwoSecondsForAConnection() throws Exception {
    var pool = dataSource.unwrap(HikariDataSource.class);

    assertThat(pool.getConnectionTimeout()).isEqualTo(2000);
  }

  @Test
  void poolConnectionsCarryTheTenSecondSocketTimeout() throws Exception {
    try (var connection = dataSource.getConnection()) {
      assertThat(connection.getNetworkTimeout()).isEqualTo(10_000);
    }
  }
}
