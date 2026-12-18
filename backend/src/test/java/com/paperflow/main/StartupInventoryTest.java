package com.paperflow.main;

import com.paperflow.systemstatus.ConfigurationOverview.Item;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class StartupInventoryTest {
    @Test
    void locatesTheActualEnvFileAndExplainsInheritedAndOverriddenValues(@TempDir Path dir) throws Exception {
        var env = new MockEnvironment();
        Path file = Files.writeString(dir.resolve(".env"), """
                PAPERFLOW_DB_HOST=db.internal
                PAPERFLOW_DB_PASSWORD=secret-password
                DATA_ROOT=custom
                OPENALEX_DB_SCHEMA=snapshot
                PAPERFLOW_MINERU_PORT=19002
                PAPERFLOW_PORT=8099
                CAUSAL_DB_SCHEMA=relations
                UNRELATED_SECRET=secret-unlisted
                """);
        new PropertiesPropertySourceLoader().load("import .env", new FileSystemResource(file))
                .forEach(env.getPropertySources()::addLast);
        env.setProperty("server.port", "8111");
        var result = inventory(env);
        assertThat(result.get("PAPERFLOW_PORT").value()).isEqualTo("8111");
        assertThat(result.get("PAPERFLOW_DB_HOST").source()).contains(file.toString());
        assertThat(result.get("PAPERFLOW_STORAGE").source()).contains("DATA_ROOT");
        assertThat(result.get("PAPERFLOW_OPENALEX_SCHEMA").value()).isEqualTo("snapshot");
        assertThat(result.get("PAPERFLOW_MINERU_URL").source()).contains("PAPERFLOW_MINERU_PORT");
        assertThat(result.get("PAPERFLOW_CAUSAL_JDBC_URL").value()).isEqualTo("db.internal:5432/openalex · relations");
        assertThat(result.toString()).doesNotContain("secret-password", "secret-unlisted", "UNRELATED_SECRET");
    }

    @Test
    void stripsJdbcCredentialsAndDistinguishesSeparateFactDatabase() throws Exception {
        var env = new MockEnvironment().withProperty("PAPERFLOW_JDBC_URL",
                "jdbc:postgresql://user:private-pass@db.internal:5555/app?password=private-value&currentSchema=main")
                .withProperty("CAUSAL_DB_USER", "private-user");
        var result = inventory(env);
        assertThat(result.get("PAPERFLOW_JDBC_URL").value()).isEqualTo("db.internal:5555/app · main");
        assertThat(result.get("CAUSAL_DB_HOST").value()).isEqualTo("localhost");
        assertThat(result.get("PAPERFLOW_SETTINGS_SECRET").value()).isEqualTo("兼容派生");
        assertThat(result.toString()).doesNotContain("private-", "password=");
    }

    private Map<String, Item> inventory(MockEnvironment env) throws IOException {
        new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml"))
                .forEach(env.getPropertySources()::addLast);
        var binder = Binder.get(env);
        var workspace = binder.bind("paperflow", WorkspaceProperties.class).get();
        var causal = binder.bind("paperflow.causal", CausalProperties.class).get();
        return new StartupInventory(env, workspace, causal).read().stream().collect(Collectors.toMap(Item::key, i -> i));
    }
}
