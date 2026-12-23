package com.ruoyi.aws.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

final class ZipImportArchive {
    static final long MAX_ARCHIVE = 256L * 1024 * 1024;
    private static final long MAX_FILE = 128L * 1024 * 1024;
    private static final long MAX_TOTAL = 1024L * 1024 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final int MAX_DEPTH = 32;

    record Plan(List<String> directories, List<ZipArchiveEntry> files, String manifestName) {}

    static final class Rejected extends RuntimeException {
        Rejected(String message) { super(message); }
    }

    private ZipImportArchive() {}

    static ZipFile open(Path archive) throws IOException {
        // Resolve local-header offsets before workers open streams on the shared ZIP channel.
        return ZipFile.builder().setPath(archive).setIgnoreLocalFileHeader(false).get();
    }

    static Plan plan(ZipFile zip) {
        var directories = new LinkedHashSet<String>();
        var files = new ArrayList<ZipArchiveEntry>();
        var explicit = new HashSet<String>();
        var names = new HashMap<String, String>();
        long bytes = 0;
        var entries = zip.getEntries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            String raw = entry.getName();
            // Commons Compress can normalize backslashes in names from DOS archives.
            if (entry.getRawName() != null) {
                for (byte value : entry.getRawName()) {
                    if (value == 0 || value == 92) throw rejected("ZIP 路径包含非法字符");
                }
            }
            if ((entry.getMethod() != ZipEntry.STORED && entry.getMethod() != ZipEntry.DEFLATED) ||
                    !zip.canReadEntryData(entry) || entry.isUnixSymlink() ||
                    (entry.getUnixMode() & 0170000) != 0 &&
                            (entry.getUnixMode() & 0170000) != (entry.isDirectory() ? 0040000 : 0100000))
                throw rejected("ZIP 包含加密条目或不支持的文件类型");
            if (entry.getSize() < 0 || entry.getSize() > MAX_FILE || entry.getCrc() < 0 ||
                    (entry.isDirectory() && (entry.getSize() != 0 || entry.getCrc() != 0)))
                throw rejected("ZIP 条目大小无效或超出单文件上限");
            bytes += entry.getSize();
            String path = entry.isDirectory() ? raw.substring(0, raw.length() - 1) : raw;
            if (bytes > MAX_TOTAL || !explicit.add(path) || explicit.size() > MAX_ENTRIES)
                throw rejected("ZIP 条目重复，或超过文件数量或解压大小上限");
            String[] segments = path.split("/", -1);
            if (segments.length > MAX_DEPTH) throw rejected("ZIP 目录层级过深");
            String prefix = "";
            for (int i = 0; i < segments.length; i++) {
                validateSegment(segments[i]);
                prefix += (i == 0 ? "" : "/") + segments[i];
                boolean directory = i < segments.length - 1 || entry.isDirectory();
                register(names, prefix, directory);
                if (directory) directories.add(prefix);
                if (names.size() > MAX_ENTRIES) throw rejected("ZIP 文件和目录总数超出上限");
            }
            if (!entry.isDirectory()) files.add(entry);
        }
        if (explicit.isEmpty()) throw rejected("ZIP 没有可导入的条目");
        String manifest = "hot-update.json";
        for (int suffix = 1; names.containsKey(collisionKey(manifest)); suffix++)
            manifest = "hot-update-" + suffix + ".json";
        return new Plan(List.copyOf(directories), List.copyOf(files), manifest);
    }

    private static void validateSegment(String segment) {
        try {
            MetadataAccess.name(segment);
        } catch (StorageFailure invalid) {
            throw rejected("ZIP 包含无效的相对路径");
        }
        if (segment.indexOf(':') >= 0 || segment.endsWith(".") || segment.indexOf('\uFFFD') >= 0)
            throw rejected("ZIP 包含无效的相对路径");
    }

    private static void register(Map<String, String> names, String path, boolean directory) {
        String identity = path + (directory ? "/" : "");
        String existing = names.putIfAbsent(collisionKey(path), identity);
        if (existing != null && !existing.equals(identity)) throw rejected("ZIP 路径重名：" + path);
    }

    private static String collisionKey(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    static String extract(ZipFile zip, ZipArchiveEntry entry, Path destination) throws IOException {
        try (var input = zip.getInputStream(entry); var output = Files.newOutputStream(destination)) {
            var crc = new CRC32();
            String digest = copy(input, output, entry.getSize(), crc);
            if (crc.getValue() != entry.getCrc()) throw rejected("ZIP 条目校验失败：" + entry.getName());
            return digest;
        }
    }

    static String copy(InputStream input, OutputStream output, long expected, CRC32 crc) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        long size = 0;
        byte[] buffer = new byte[64 * 1024];
        for (int read; (read = input.read(buffer)) != -1;) {
            size += read;
            if (size > expected) throw rejected("ZIP 实际字节数超过声明大小");
            digest.update(buffer, 0, read);
            if (crc != null) crc.update(buffer, 0, read);
            output.write(buffer, 0, read);
        }
        if (size != expected) throw rejected("ZIP 实际字节数与声明大小不一致");
        return HexFormat.of().formatHex(digest.digest());
    }

    static Rejected rejected(String message) { return new Rejected(message); }
}
