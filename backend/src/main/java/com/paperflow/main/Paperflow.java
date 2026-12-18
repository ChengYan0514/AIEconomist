package com.paperflow.main;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.paperflow")
@MapperScan("com.paperflow.adapters.persistence")
@EnableConfigurationProperties({WorkspaceProperties.class, CausalProperties.class, MineruProperties.class})
@EnableScheduling
public class Paperflow {
    public static void main(String[] args) throws java.io.IOException {
        var arguments = new org.springframework.boot.DefaultApplicationArguments(args);
        if (arguments.containsOption("migrate-ready")) {
            System.exit(ReadyMigrationCommand.run(arguments));
            return;
        }
        SpringApplication.run(Paperflow.class, args);
    }
}
