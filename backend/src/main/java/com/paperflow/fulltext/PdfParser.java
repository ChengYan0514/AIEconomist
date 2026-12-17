package com.paperflow.fulltext;

import com.paperflow.paper.model.Paper;
import java.io.IOException;
import java.util.function.Consumer;

public interface PdfParser {
    Profile profile();

    void parse(Paper paper, ParseArtifact staging, Profile expected, ParseTask previous, Consumer<ParseTask> remember)
            throws IOException, InterruptedException;

    record Profile(String parserFingerprint, String serviceIdentity) {}
}
