package com.paperflow.adapters.files;

import com.paperflow.paper.model.PaperConflict;
import com.paperflow.settings.ServiceSettings.MineruConfig;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MineruDeploymentTest {
    private static final URI LOCAL = URI.create("http://localhost:18002");
    private static final URI OTHER = URI.create("http://localhost:18003");

    @Test
    void recoveryRejectsAnotherInstanceBeforeUsingItsTaskId() throws Exception {
        var settings = new MineruConfig(LOCAL, "", 10);
        var old = new MineruDeployment(LOCAL, "same-parser", "old").profile(settings);
        var deployment = new MineruDeployment(LOCAL, "same-parser", "new");
        var timeout = java.time.Duration.ofMillis(200);
        try (var client = new MineruTasks(null, new com.fasterxml.jackson.databind.ObjectMapper(), () -> settings,
                deployment, 1, timeout, timeout, timeout)) {
            var outcome = new java.util.concurrent.atomic.AtomicReference<Exception>();
            var previous = new com.paperflow.fulltext.ParseTask("old-task", "old-file", true);
            client.parse(java.util.List.of(new com.paperflow.fulltext.PdfParser.Input(
                    null, null, old, previous, System.nanoTime(),
                    task -> { throw new AssertionError("Old checkpoint must not be sent"); },
                    (error, deadline) -> outcome.set(error))));
            assertThat(client.profile().parserFingerprint()).isEqualTo(old.parserFingerprint());
            assertThat(outcome.get()).isInstanceOf(PaperConflict.class).hasMessageContaining("解析配置已变化");
        }
    }

    @Test void fingerprintsOnlyEffectiveParsingOptionsAndRequiresAnAttestedEndpoint() {
        var deployment = new MineruDeployment(LOCAL, "image-sha+weights-sha+patch-v2");
        var typical = deployment.profile(new MineruConfig(LOCAL, "basic", 60));
        assertThat(typical.parserFingerprint()).matches("[a-f0-9]{64}");
        assertThat(deployment.profile(new MineruConfig(LOCAL, "basic", 90))).isEqualTo(typical);
        assertThat(deployment.profile(new MineruConfig(LOCAL, "standard", 60)).parserFingerprint())
                .isNotEqualTo(typical.parserFingerprint());
        assertThat(new MineruDeployment(OTHER, deployment.version()).profile(new MineruConfig(OTHER, "basic", 60)))
                .satisfies(profile -> {
                    assertThat(profile.parserFingerprint()).isEqualTo(typical.parserFingerprint());
                    assertThat(profile.serviceIdentity()).isNotEqualTo(typical.serviceIdentity());
                });
        assertThatThrownBy(() -> deployment.profile(new MineruConfig(OTHER, "basic", 60))).isInstanceOf(PaperConflict.class);
        assertThatThrownBy(() -> new MineruDeployment(LOCAL, "").profile(new MineruConfig(LOCAL, "basic", 60)))
                .isInstanceOf(PaperConflict.class);
    }
}
