package com.paperflow.fulltext;

import com.paperflow.paper.model.Paper;
import java.util.List;
import java.util.function.Consumer;

public interface PdfParser {
    Profile profile();

    /** Reports each result once and joins all work before returning, including on interruption. */
    void parse(List<Input> batch) throws InterruptedException;

    /** completion receives null on success, or the failure for this paper. */
    record Input(Paper paper, ParseArtifact staging, Profile profile, ParseTask previous, long started,
                 Consumer<ParseTask> remember, Completion completion) {}

    @FunctionalInterface interface Completion {
        void accept(Exception failure, long deadline);
    }

    record Profile(String parserFingerprint, String serviceIdentity) {}
}
