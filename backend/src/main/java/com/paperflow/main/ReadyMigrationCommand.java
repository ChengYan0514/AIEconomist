package com.paperflow.main;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paperflow.account.Accounts;
import com.paperflow.fulltext.ReadyMigration;
import com.paperflow.job.JobKind;
import com.paperflow.job.JobStore;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.CharBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

final class ReadyMigrationCommand {
    private ReadyMigrationCommand() {}

    static int run(ApplicationArguments args) throws IOException {
        String actor = Accounts.normalizeUsername(single(args, "migration-user"));
        Path output = Path.of(single(args, "migration-output"));
        boolean apply = args.containsOption("apply");
        List<String> papers = args.getOptionValues("migration-paper");
        if (args.containsOption("migration-paper") && (papers == null || papers.isEmpty() || papers.stream().anyMatch(String::isBlank))) {
            throw new IllegalArgumentException("请为每个 --migration-paper 指定论文 ID");
        }
        if (apply && !args.getOptionValues("apply").isEmpty()) throw new IllegalArgumentException("请使用无值的 --apply 开关");
        var application = new SpringApplication(Paperflow.class);
        application.addInitializers(context -> context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("readyMigrationCommand", Map.of("server.port", "-1", "spring.flyway.enabled", "false",
                        "paperflow.ready-migration", "true"))));
        try (var context = application.run(args.getSourceArgs())) {
            authenticate(context, actor);
            if (apply) requireDrained(context.getBean(JobStore.class));
            try (var writer = Files.newBufferedWriter(output, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                return export(context, actor, apply, papers == null ? List.of() : papers, writer);
            }
        }
    }

    private static int export(ConfigurableApplicationContext context, String actor, boolean apply, List<String> papers,
                              BufferedWriter output) {
        var json = context.getBean(ObjectMapper.class);
        var errors = new AtomicBoolean();
        context.getBean(ReadyMigration.class).run(actor, !apply, papers, report -> {
            try {
                output.write(json.writeValueAsString(report));
                output.newLine();
                output.flush();
                if (report.error() != null) errors.set(true);
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
        return errors.get() ? 1 : 0;
    }

    private static void authenticate(ConfigurableApplicationContext context, String actor) {
        var console = System.console();
        if (console == null) throw new IllegalArgumentException("请在终端运行迁移命令以输入管理员密码");
        char[] password = console.readPassword("管理员 %s 密码: ", actor);
        if (password == null) throw new IllegalArgumentException("需要管理员密码");
        try {
            var accounts = context.getBean(Accounts.class);
            var access = accounts.access(actor);
            var credentials = accounts.credentials(actor);
            var encoder = context.getBean(PasswordEncoder.class);
            if (access == null || !access.permissions().contains(com.paperflow.account.model.Permission.SYSTEM_MANAGE)
                    || credentials == null || !credentials.enabled() || credentials.mustChangePassword()
                    || !encoder.matches(CharBuffer.wrap(password), credentials.passwordHash())) {
                throw new IllegalArgumentException("系统管理员账号验证失败");
            }
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static void requireDrained(JobStore jobs) {
        for (JobKind kind : List.of(JobKind.PARSE, JobKind.PUBLISH, JobKind.ORIGINAL_IMPORT)) {
            if (jobs.count(kind, "QUEUED") + jobs.count(kind, "RUNNING") > 0) {
                throw new IllegalArgumentException("请先冻结原件写入并排空相关任务");
            }
        }
    }

    private static String single(ApplicationArguments args, String name) {
        var values = args.getOptionValues(name);
        if (values == null || values.size() != 1 || values.get(0).isBlank()) {
            throw new IllegalArgumentException("请指定 --" + name);
        }
        return values.get(0);
    }
}
