package com.paperflow.adapters.files;

import com.paperflow.original.OriginalArchive.Row;
import com.paperflow.paper.model.PaperMetadata;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ZipManifest {
    private static final int MAX_ROWS = 3000;
    private static final int MAX_MANIFEST = 8 * 1024 * 1024;
    private static final long MAX_UNPACKED = 3L * 1024 * 1024 * 1024;

    static ZipEntry validateEntries(ZipFile zip) {
        var entries = zip.entries();
        var names = new java.util.HashSet<String>();
        ZipEntry csv = null;
        long declared = 0;
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            String name = entry.getName();
            if (!safe(name) || !names.add(name) || names.size() > 10000) {
                throw new IllegalArgumentException("压缩包含非法路径、重复名称或过多文件");
            }
            if (entry.isDirectory()) continue;
            long size = Math.max(0, entry.getSize());
            if (size > MAX_UNPACKED - declared) throw new IllegalArgumentException("压缩包解压体积超过 3 GiB");
            declared += size;
            if (name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
                if (csv != null) throw new IllegalArgumentException("压缩包应包含且仅包含一个 CSV");
                csv = entry;
            }
        }
        if (csv == null) throw new IllegalArgumentException("压缩包内找不到 CSV");
        return csv;
    }

    static List<Row> read(ZipFile zip, ZipEntry csv) throws IOException {
        if (csv.getSize() > MAX_MANIFEST) throw new IllegalArgumentException("CSV 超过 8 MiB");
        var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setTrim(true).build();
        try (var input = new ManifestInput(zip.getInputStream(csv));
             var text = new PushbackReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()))) {
            int first = text.read();
            if (first != -1 && first != '\uFEFF') text.unread(first);
            try (var parser = format.parse(text)) {
                if (!parser.getHeaderNames().containsAll(List.of("source_id", "year", "paper_title", "authors", "file_path"))) {
                    throw new IllegalArgumentException("CSV 缺少 source_id、year、paper_title、authors 或 file_path");
                }
                List<Row> rows = new ArrayList<>();
                for (CSVRecord record : parser) {
                    if (rows.size() == MAX_ROWS) throw new IllegalArgumentException("每个 ZIP 最多导入 3000 条记录");
                    rows.add(row(zip, rows.size() + 1, record));
                }
                if (rows.isEmpty()) throw new IllegalArgumentException("CSV 没有可预检的行");
                return rows;
            }
        } catch (UncheckedIOException error) {
            throw invalidCsv(error.getCause());
        } catch (IOException error) {
            throw invalidCsv(error);
        }
    }

    private static IllegalArgumentException invalidCsv(IOException error) {
        String message = error instanceof CharacterCodingException ? "CSV 必须是 UTF-8 编码" : "CSV 格式有误";
        return new IllegalArgumentException(message, error);
    }

    private static Row row(ZipFile zip, int number, CSVRecord row) {
        String title = value(row, "paper_title");
        String path = value(row, "file_path");
        try {
            var data = new PaperMetadata(value(row, "source_id"), Integer.parseInt(value(row, "year")), title,
                    value(row, "authors"), value(row, "doi"), value(row, "url"), value(row, "provider"));
            String type = entryType(zip, path);
            return new Row(number, title, path, type, data, null);
        } catch (NumberFormatException error) {
            return new Row(number, title, path, null, null, "发表年份应为四位数字");
        } catch (IllegalArgumentException | IOException error) {
            String message = error instanceof IOException ? "包内文件无法读取" : error.getMessage();
            return new Row(number, title, path, null, null, message);
        }
    }

    static String entryType(ZipFile zip, String path) throws IOException {
        if (!safe(path)) throw new IllegalArgumentException("file_path 不是有效的包内相对路径");
        ZipEntry entry = zip.getEntry(path);
        if (entry == null || entry.isDirectory()) throw new IllegalArgumentException("包内找不到该原件");
        if (entry.getSize() > FileStorage.MAX_PDF_BYTES) throw new IllegalArgumentException("单个原件超过 100 MiB");
        String lower = path.toLowerCase(Locale.ROOT);
        String type = lower.endsWith(".pdf") ? "PDF" : lower.endsWith(".xml") ? "XML" :
                lower.endsWith(".html") || lower.endsWith(".htm") ? "HTML" : "";
        try (var stream = zip.getInputStream(entry)) {
            FileStorage.validateHeader(stream.readNBytes(1024), type);
        }
        return type;
    }

    private static boolean safe(String name) {
        if (name == null || name.isBlank() || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || name.indexOf('\0') >= 0) return false;
        Path path = Path.of(name);
        return !path.isAbsolute() && path.getNameCount() > 0 && !path.normalize().toString().isEmpty()
                && path.normalize().equals(path) && !path.startsWith("..");
    }

    private static String value(CSVRecord record, String key) {
        return record.isMapped(key) && record.isSet(key) ? record.get(key) : "";
    }

    private static final class ManifestInput extends FilterInputStream {
        private int remaining = MAX_MANIFEST;

        ManifestInput(InputStream stream) { super(stream); }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value >= 0) consume(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = in.read(bytes, offset, Math.min(length, remaining + 1));
            if (count > 0) consume(count);
            return count;
        }

        private void consume(int count) {
            remaining -= count;
            if (remaining < 0) throw new IllegalArgumentException("CSV 超过 8 MiB");
        }
    }
}
