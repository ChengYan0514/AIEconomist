package com.paperflow.main;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named = "PAPERFLOW_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class CausalPoolConfigurationTest {
    @Test
    void separateCausalDatasourceHasAnIndependentPoolLimitAndUsesDatabaseSessionDefaults() {
        String url = System.getenv("PAPERFLOW_TEST_JDBC_URL");
        String user = System.getenv().getOrDefault("PAPERFLOW_TEST_DB_USER", "paperflow");
        String password = System.getenv().getOrDefault("PAPERFLOW_TEST_DB_PASSWORD", "");
        var config = new CausalConfiguration();
        var main = mock(DataSource.class);
        var mainTx = new TransactionTemplate();
        try (var shared = config.causalDatabase(main, mainTx, causal(""), url, user, password, 3);
             var separate = config.causalDatabase(main, mainTx, causal(url), url, user, password, 3)) {
            assertThat(shared.dataSource()).isSameAs(main);
            assertThat(shared.transactions()).isSameAs(mainTx);
            var pool = (HikariDataSource) separate.dataSource();
            assertThat(pool.getMaximumPoolSize()).isEqualTo(3);
            assertThat(pool.getConnectionInitSql()).isNull();
            assertThat(new JdbcTemplate(pool).queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        }
    }

    private CausalProperties causal(String url) {
        return new CausalProperties(false, null, URI.create("http://localhost:18003"), null, 2, 100, 100,
                null, url, "", "", "", "", "", "");
    }
}
