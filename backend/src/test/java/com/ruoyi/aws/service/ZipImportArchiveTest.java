package com.ruoyi.aws.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipImportArchiveTest {
    @TempDir Path scratch;

    @Test void preservesImplicitAndEmptyDirectoriesAndDoesNotReplaceExistingManifest() throws Exception {
        try (var zip = open("root/nested/game.js", "root/空目录/", "hot-update.json")) {
            var plan = ZipImportArchive.plan(zip);
            assertThat(plan.directories()).containsExactly("root", "root/nested", "root/空目录");
            assertThat(plan.files()).extracting(ZipEntry::getName).containsExactly("root/nested/game.js", "hot-update.json");
            assertThat(plan.manifestName()).isEqualTo("hot-update-1.json");
            Path content = scratch.resolve("content");
            assertThat(ZipImportArchive.extract(zip, plan.files().getFirst(), content)).isEqualTo(MetadataAccess.hash("test"));
            assertThat(Files.readString(content)).isEqualTo("test");
        }
    }

    @Test void rejectsUnsafePathsAndFileDirectoryCollisions() throws Exception {
        for (String name : new String[] {"../game.js", "C:/game.js", "/game.js", "root//game.js", "root\\game.js"}) {
            try (var zip = open(name)) {
                assertThatThrownBy(() -> ZipImportArchive.plan(zip)).isInstanceOf(ZipImportArchive.Rejected.class);
            }
        }
        try (var zip = open("Data", "data/game.js")) {
            assertThatThrownBy(() -> ZipImportArchive.plan(zip)).isInstanceOf(ZipImportArchive.Rejected.class);
        }
    }

    @Test void resolvesDataOffsetsBeforeParallelExtraction() throws Exception {
        try (var zip = open("root/a.js", "root/b.js")) {
            assertThat(ZipImportArchive.plan(zip).files()).allSatisfy(
                    entry -> assertThat(entry.getDataOffset()).isGreaterThanOrEqualTo(0));
        }
    }

    private ZipFile open(String... entries) throws Exception {
        Path archive = Files.createTempFile(scratch, "test-", ".zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String entry : entries) {
                out.putNextEntry(new ZipEntry(entry));
                if (!entry.endsWith("/")) out.write("test".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return ZipImportArchive.open(archive);
    }
}
