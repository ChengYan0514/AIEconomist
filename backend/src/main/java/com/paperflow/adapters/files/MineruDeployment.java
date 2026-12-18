package com.paperflow.adapters.files;

import com.paperflow.fulltext.PdfParser.Profile;
import com.paperflow.fulltext.Sha256;
import com.paperflow.paper.model.PaperConflict;
import com.paperflow.settings.ServiceSettings.MineruConfig;

import java.net.URI;

public record MineruDeployment(URI endpoint, String version, String instanceId) {
    public MineruDeployment(URI endpoint, String version) {
        this(endpoint, version, "");
    }

    public boolean matches(MineruConfig config) {
        return version.strip().matches("[a-zA-Z0-9:+._@/-]{1,1024}") && base(endpoint).equals(base(config.url()));
    }

    Profile profile(MineruConfig config) {
        URI base = base(config.url());
        if (!matches(config)) {
            throw new PaperConflict("PARSER_VERSION_UNKNOWN", "请为当前 MinerU 服务登记已核验的解析部署版本");
        }
        String tier = config.tier().isBlank() ? "deployment-default" : config.tier();
        String fingerprint = Sha256.text(String.join("\n", "mineru-v1", version.strip(), tier,
                "ocr=auto", "output=default", "mineru-content=1", "manifest=1"));
        String instance = instanceId.isBlank() ? base.toASCIIString() : base.toASCIIString() + "\n" + instanceId.strip();
        return new Profile(fingerprint, Sha256.text(instance));
    }

    static URI base(URI uri) {
        return URI.create(uri.normalize().toString().replaceFirst("/+$", "") + "/");
    }
}
