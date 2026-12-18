package com.paperflow.main;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class EnvConfigDriftTest {
    private static final Pattern ENV_KEY = Pattern.compile("^(?:#\\s*)?([A-Z][A-Z0-9_]*)=");
    private static final Pattern SPRING_PLACEHOLDER = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]+)");
    private static final Pattern VITE_ENV = Pattern.compile("\\benv\\.([A-Z][A-Z0-9_]+)\\b");
    private static final Pattern PYTHON_ENV = Pattern.compile("os\\.environ(?:\\.get\\(\\s*|\\[\\s*)\"([A-Z][A-Z0-9_]+)\"");
    private static final Set<String> INTERNAL_ENGINE_VARS = Set.of(
            "CAUSAL_ENGINE_WORK_DIR", "CAUSAL_ENGINE_CONFIG", "CAUSAL_PROFILE_VERSION", "CAUSAL_MAX_CALLS");

    @Test
    void envExampleMatchesAllRuntimeEnvironmentVariablesWithoutDrift() throws IOException {
        Path repoRoot = findRepoRoot();
        Set<String> documented = new HashSet<>();
        Set<String> duplicates = new HashSet<>();
        for (String raw : Files.readAllLines(repoRoot.resolve(".env.example"))) {
            Matcher match = ENV_KEY.matcher(raw.strip());
            if (match.find() && !documented.add(match.group(1))) {
                duplicates.add(match.group(1));
            }
        }
        assertThat(duplicates).as("duplicate keys in .env.example").isEmpty();

        var inventory = Files.readAllLines(repoRoot.resolve("backend/src/main/resources/configuration-catalog.txt"))
                .stream().filter(line -> !line.startsWith("#")).map(line -> line.split("[|]")[0]).toList();
        assertThat(inventory).containsExactlyInAnyOrderElementsOf(documented);

        Set<String> referenced = new HashSet<>();
        for (String relative : List.of(
                "backend/src/main/resources/application.yml",
                "backend/src/main/java/com/paperflow/main/SettingsConfiguration.java",
                "backend/src/main/java/com/paperflow/main/VectorConfiguration.java",
                "compose.yaml")) {
            collectMatches(repoRoot.resolve(relative), SPRING_PLACEHOLDER, referenced);
        }
        collectMatches(repoRoot.resolve("frontend/vite.config.ts"), VITE_ENV, referenced);
        Set<String> engineVars = new HashSet<>();
        collectMatches(repoRoot.resolve("causal-engine/app.py"), PYTHON_ENV, engineVars);
        engineVars.removeAll(INTERNAL_ENGINE_VARS);
        referenced.addAll(engineVars);

        assertThat(documented)
                .as(".env.example must stay in sync with runtime environment variable references")
                .containsExactlyInAnyOrderElementsOf(referenced);
    }

    @Test
    void inventoryBindingsAndInlineDefaultsMatchTheActualConfiguration() throws IOException {
        Path root = findRepoRoot().resolve("backend/src/main");
        String sources = Files.readString(root.resolve("resources/application.yml"))
                + Files.readString(root.resolve("java/com/paperflow/main/SettingsConfiguration.java"))
                + Files.readString(root.resolve("java/com/paperflow/main/VectorConfiguration.java"));
        var yaml = new org.springframework.boot.env.YamlPropertySourceLoader()
                .load("app", new org.springframework.core.io.ClassPathResource("application.yml")).get(0);
        for (String line : Files.readAllLines(root.resolve("resources/configuration-catalog.txt"))) {
            if (line.startsWith("#")) continue;
            String[] columns = line.split("[|]", -1);
            assertThat(columns).hasSize(6);
            String binding = columns[5];
            String prefix = "${" + columns[0] + ":";
            if (binding.startsWith("=")) assertThat(sources).contains(prefix + binding.substring(1) + "}");
            else if (!binding.isEmpty()) assertThat(yaml.getProperty(binding)).as(columns[0]).asString().startsWith(prefix);
        }
    }

    @Test
    void vectorDeploymentOptionsDocumentTheConfiguredDefaults() throws IOException {
        Path root = findRepoRoot();
        String yaml = Files.readString(root.resolve("backend/src/main/resources/application.yml"));
        String example = Files.readString(root.resolve(".env.example"));
        for (String binding : List.of("PAPERFLOW_VECTOR_MILVUS_TRANSPORT:rest", "PAPERFLOW_VECTOR_EMBEDDING_ENCODING:float",
                "PAPERFLOW_VECTOR_SYNC_BATCH_SIZE:200", "PAPERFLOW_VECTOR_BUFFER_BYTES:134217728",
                "MILVUS_DATABASE:default", "MILVUS_TOKEN:")) {
            assertThat(yaml).contains("${" + binding + "}");
            assertThat(example.lines()).contains("# " + binding.replace(':', '='));
        }
    }

    @Test
    void causalRefreshTimingsDocumentTheConfiguredDefaults() throws IOException {
        Path root = findRepoRoot();
        String yaml = Files.readString(root.resolve("backend/src/main/resources/application.yml"));
        String example = Files.readString(root.resolve(".env.example"));
        assertThat(yaml).contains("${PAPERFLOW_CAUSAL_REFRESH_IDLE_MS:10000}",
                "${PAPERFLOW_CAUSAL_REFRESH_MAX_WAIT_MS:60000}");
        assertThat(example.lines()).contains("# PAPERFLOW_CAUSAL_REFRESH_IDLE_MS=10000",
                "# PAPERFLOW_CAUSAL_REFRESH_MAX_WAIT_MS=60000");
    }

    @Test
    void causalTransportAndWorkerDefaultsAgreeAcrossDeploymentFiles() throws IOException {
        Path root = findRepoRoot();
        String spring = Files.readString(root.resolve("backend/src/main/resources/application.yml"));
        String compose = Files.readString(root.resolve("compose.yaml"));
        String sidecar = Files.readString(root.resolve("causal-engine/app.py"));
        String example = Files.readString(root.resolve(".env.example"));
        assertThat(spring).contains("${PAPERFLOW_CAUSAL_SSE_ENABLED:true}");
        assertThat(example.lines()).contains("# PAPERFLOW_CAUSAL_SSE_ENABLED=true");
        for (String entry : List.of("CAUSAL_ENGINE_MAX_WORKERS=2", "CAUSAL_ENGINE_WORKER_MODE=pool",
                "CAUSAL_ENGINE_TASK_TIMEOUT_SECONDS=3600")) {
            String[] parts = entry.split("=");
            assertThat(example.lines()).contains("# " + entry);
            assertThat(compose).contains("${" + parts[0] + ":-" + parts[1] + "}");
            assertThat(sidecar).contains("os.environ.get(\"" + parts[0] + "\", \"" + parts[1] + "\")");
        }
    }

    private static void collectMatches(Path file, Pattern pattern, Set<String> target) throws IOException {
        Matcher matcher = pattern.matcher(Files.readString(file));
        while (matcher.find()) target.add(matcher.group(1));
    }

    private static Path findRepoRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null && !Files.isRegularFile(current.resolve(".env.example"))) {
            current = current.getParent();
        }
        assertThat(current).as("repository root containing .env.example").isNotNull();
        return current;
    }
}
