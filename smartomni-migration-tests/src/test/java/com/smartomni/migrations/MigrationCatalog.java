package com.smartomni.migrations;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Versioned Flyway migrations shipped in {@code classpath:db/migration}, read from the files themselves
 * so tests expecting "every migration applied" do not need a new hardcoded count for each V&lt;n&gt; file.
 */
final class MigrationCatalog {

    private static final Pattern VERSIONED = Pattern.compile("^V(\\d+(?:[._]\\d+)*)__.+\\.sql$");
    private static final List<BigDecimal> VERSIONS = load();

    private MigrationCatalog() {
    }

    /** Number of versioned migrations available. */
    static int count() {
        return VERSIONS.size();
    }

    /** Number of versioned migrations strictly newer than {@code version} (what a migrate from that version runs). */
    static int countAfter(String version) {
        BigDecimal from = toNumber(version);
        return (int) VERSIONS.stream().filter(v -> v.compareTo(from) > 0).count();
    }

    private static List<BigDecimal> load() {
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:db/migration/V*__*.sql");
            List<BigDecimal> versions = Arrays.stream(resources)
                    .map(Resource::getFilename)
                    .filter(Objects::nonNull)
                    .map(VERSIONED::matcher)
                    .filter(Matcher::matches)
                    .map(m -> toNumber(m.group(1)))
                    .distinct()
                    .sorted()
                    .toList();
            if (versions.isEmpty()) {
                throw new IllegalStateException("No versioned migrations found on classpath:db/migration");
            }
            return versions;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Flyway compares versions part by part; migrations here are plain integers, so a decimal is enough.
    private static BigDecimal toNumber(String version) {
        return new BigDecimal(version.replace('_', '.'));
    }
}
