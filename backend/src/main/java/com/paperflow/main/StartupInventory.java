package com.paperflow.main;

import com.paperflow.systemstatus.ConfigurationOverview.Item;
import org.springframework.boot.origin.OriginLookup;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

final class StartupInventory {
    private static final Set<String> DB_PARTS = Set.of("HOST", "PORT", "NAME", "SCHEMA");
    private final ConfigurableEnvironment env;
    private final WorkspaceProperties workspace;
    private final CausalProperties causal;

    StartupInventory(ConfigurableEnvironment env, WorkspaceProperties workspace, CausalProperties causal) {
        this.env = env;
        this.workspace = workspace;
        this.causal = causal;
    }

    List<Item> read() throws IOException {
        return new ClassPathResource("configuration-catalog.txt").getContentAsString(StandardCharsets.UTF_8)
                .lines().filter(line -> !line.startsWith("#")).map(this::item).toList();
    }

    private record Value(String text, String source) {}

    private Item item(String line) {
        String[] c = line.split("[|]", -1);
        String key = c[0], binding = c[5];
        Value value = switch (c[4]) {
            case "vite", "mineru-compose", "causal-compose" -> new Value("需在部署端核对", "外部进程");
            case "java" -> resolve(key, binding);
            default -> new Value("", source(key, binding));
        };
        return new Item(key, c[1], c[2], c[3], c[4], value.text(), value.source(), null);
    }

    private Value resolve(String key, String binding) {
        String source = source(key, binding);
        if (key.equals("PAPERFLOW_STORAGE")) {
            return new Value(workspace.storage().toAbsolutePath().normalize().toString(), source);
        }
        if (key.equals("PAPERFLOW_LEGACY_STORAGE") || key.equals("DATA_ROOT")) {
            return source("PAPERFLOW_STORAGE", "paperflow.storage").endsWith(" · " + key)
                    ? new Value(workspace.storage().toAbsolutePath().normalize().toString(), origin(key))
                    : unused("见 PAPERFLOW_STORAGE");
        }
        if (key.equals("OPENALEX_DB_SCHEMA") && explicit("PAPERFLOW_OPENALEX_SCHEMA", "paperflow.openalex-schema")) {
            return unused("采用 PAPERFLOW_OPENALEX_SCHEMA");
        }
        if (key.equals("PAPERFLOW_JDBC_URL")) {
            return new Value(database(env.getRequiredProperty(binding)), explicit(key, binding) ? source : "主库参数拼接");
        }
        if (key.startsWith("PAPERFLOW_DB_") && DB_PARTS.contains(key.substring("PAPERFLOW_DB_".length()))
                && explicit("PAPERFLOW_JDBC_URL", "spring.datasource.url")) return unused("采用主库连接地址");
        if (key.equals("PAPERFLOW_CAUSAL_JDBC_URL") || key.startsWith("CAUSAL_DB_") && !key.endsWith("POOL_SIZE")) {
            return causalValue(key, binding, source);
        }
        if ((key.equals("MILVUS_USER") || key.equals("MILVUS_PASSWORD"))
                && !env.getProperty("paperflow.vector.milvus-token", "").isBlank()) return unused("采用 MILVUS_TOKEN");
        String raw = binding.startsWith("=") ? env.getProperty(key, binding.substring(1))
                : env.getProperty(binding.isEmpty() ? key : binding, "");
        if (key.equals("PAPERFLOW_SETTINGS_SECRET") && raw.isBlank()) return new Value("兼容派生", "程序默认");
        return new Value(safe(key, raw), source);
    }

    private Value causalValue(String key, String binding, String source) {
        boolean separate = causal.hasSeparateDatasource();
        if (key.equals("PAPERFLOW_CAUSAL_JDBC_URL")) {
            String main = env.getRequiredProperty("spring.datasource.url");
            String address = separate ? CausalConfiguration.resolveCausalUrl(causal, main) : main;
            return new Value(database(address), !separate ? "沿用主库" : causal.jdbcUrl().isBlank() ? "事实库参数拼接" : source);
        }
        if (key.equals("CAUSAL_DB_PASSWORD") || key.equals("CAUSAL_DB_USER")) {
            String raw = key.endsWith("USER") ? causal.dbUser() : causal.dbPassword();
            return !separate || raw.isBlank() ? new Value("沿用主库", "沿用主库") : new Value(safe(key, raw), source);
        }
        if (!separate) return new Value("沿用主库", "沿用主库");
        if (!causal.jdbcUrl().isBlank()) return unused("采用事实库连接地址");
        String raw = env.getProperty(binding, "").strip();
        if (!raw.isBlank()) return new Value(raw, source);
        if (causal.dbHost().isBlank() && causal.dbPort().isBlank() && causal.dbName().isBlank()
                && !causal.dbSchema().isBlank()) return new Value("沿用主库", "沿用主库");
        return new Value(switch (key) {
            case "CAUSAL_DB_HOST" -> "localhost";
            case "CAUSAL_DB_PORT" -> "5432";
            case "CAUSAL_DB_NAME" -> "openalex";
            default -> "widi_chengyan";
        }, "程序默认");
    }

    private String source(String key, String binding) {
        if (overridden(key, binding)) return origin(binding) + " · " + binding;
        if (env.containsProperty(key)) return origin(key);
        var fallback = switch (key) {
            case "PAPERFLOW_STORAGE" -> List.of("PAPERFLOW_LEGACY_STORAGE", "DATA_ROOT");
            case "PAPERFLOW_OPENALEX_SCHEMA" -> List.of("OPENALEX_DB_SCHEMA");
            case "PAPERFLOW_MINERU_URL" -> List.of("PAPERFLOW_MINERU_PORT");
            case "PAPERFLOW_CAUSAL_ENGINE_URL" -> List.of("PAPERFLOW_CAUSAL_ENGINE_PORT");
            default -> List.<String>of();
        };
        for (String alias : fallback) {
            if (env.containsProperty(alias)) return origin(alias) + " · " + alias;
        }
        return "程序默认";
    }

    private boolean explicit(String key, String binding) {
        return env.containsProperty(key) || overridden(key, binding);
    }

    private boolean overridden(String key, String binding) {
        if (binding.isEmpty() || binding.startsWith("=")) return false;
        var property = first(binding);
        return property != null && !String.valueOf(property.getProperty(binding)).startsWith("${" + key + ":");
    }

    private PropertySource<?> first(String key) {
        for (var source : env.getPropertySources()) {
            if (!source.getName().equals("configurationProperties") && source.containsProperty(key)) return source;
        }
        return null;
    }

    private String origin(String key) {
        var source = first(key);
        if (source == null) return "程序默认";
        String name = source.getName();
        if (OriginLookup.getOrigin(source, key) instanceof TextResourceOrigin origin
                && ".env".equals(origin.getResource().getFilename())) {
            try {
                return ".env · " + origin.getResource().getFile().toPath().toAbsolutePath().normalize();
            } catch (IOException unavailable) {
                return ".env";
            }
        }
        if (name.contains(".env")) return ".env";
        return switch (name) {
            case "systemEnvironment" -> "进程环境";
            case "systemProperties" -> "JVM 参数";
            case "commandLineArgs" -> "启动命令";
            default -> "Spring 配置";
        };
    }

    private static Value unused(String reason) {
        return new Value(reason, "未采用");
    }

    private static String safe(String key, String raw) {
        if (raw.isBlank()) return "未设置";
        if (key.matches(".*_(PASSWORD|SECRET|TOKEN|USER|USERNAME|API_KEY)$")) return "已设置";
        if (key.endsWith("_URL") || key.endsWith("_URI")) {
            try {
                URI url = URI.create(raw);
                if (url.getHost() == null || url.getUserInfo() != null || url.getQuery() != null
                        || url.getFragment() != null) return "已设置（地址隐藏）";
            } catch (IllegalArgumentException ignored) {
                return "已设置（地址隐藏）";
            }
        }
        return raw;
    }

    private static String database(String raw) {
        try {
            URI uri = URI.create(raw.substring("jdbc:".length()));
            if (!"postgresql".equals(uri.getScheme()) || uri.getHost() == null
                    || !uri.getRawPath().matches("/[a-zA-Z0-9_.-]+")) return "已设置（地址隐藏）";
            String address = uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getRawPath();
            if (uri.getRawQuery() != null) {
                for (String part : uri.getRawQuery().split("&")) {
                    if (part.matches("currentSchema=[a-zA-Z0-9_,]+")) return address + " · " + part.substring(14);
                }
            }
            return address;
        } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) {
            return "已设置（地址隐藏）";
        }
    }
}
