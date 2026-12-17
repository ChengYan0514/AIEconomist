package com.paperflow.adapters.web;

import com.paperflow.account.model.AccountAccess;
import com.paperflow.paper.model.Paper;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class FileResponse {
    private FileResponse() {}

    static ResponseEntity.BodyBuilder headers(Paper paper, AccountAccess account, String resourceId,
                                              Path path, boolean legacy) throws IOException {
        var response = ResponseEntity.ok().varyBy(HttpHeaders.COOKIE);
        if (legacy) return response.cacheControl(CacheControl.noStore());
        var file = Files.readAttributes(path, BasicFileAttributes.class);
        String version = String.join("\0", paper.paperId(), Long.toString(paper.revision()),
                String.valueOf(paper.publishedParseId()), resourceId, path.toString(),
                file.lastModifiedTime().toString(), Long.toString(file.size()), account.username(),
                Long.toString(account.credentialVersion()));
        return response.header(HttpHeaders.CACHE_CONTROL, "private, no-cache").eTag(etag(version));
    }

    private static String etag(String version) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(version.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
