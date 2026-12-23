package com.ruoyi.aws.service;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Inserts one bounded set of rows in a single database round trip. */
final class MetadataBatch {
    private MetadataBatch() {}

    static void insert(JdbcTemplate sql, String statement, String placeholders, List<Object[]> rows) {
        String values = String.join(",", Collections.nCopies(rows.size(), placeholders));
        Object[] arguments = rows.stream().flatMap(Arrays::stream).toArray();
        if (sql.update(statement + values, arguments) != rows.size()) throw StorageFailure.metadataConflict();
    }
}
