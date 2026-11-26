package io.github.wadiobao.sqloptz.spring;

import io.github.wadiobao.sqloptz.api.Mode;
import io.github.wadiobao.sqloptz.api.Severity;
import io.github.wadiobao.sqloptz.jdbc.metadata.JdbcMetadataExtractor;
import io.github.wadiobao.sqloptz.rule.lint.LargeOffsetRule;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for {@code sql-optz} Spring Boot auto-configuration.
 *
 * @since 0.1.0
 */
@ConfigurationProperties(prefix = "sql-optz")
public class SqlOptzProperties {

    /** Master switch to enable or disable the proxy and rules. */
    private boolean enabled = true;

    /** Default mode applied to rules without an explicit override. */
    private Mode defaultMode = Mode.OBSERVE;

    /** When {@code true}, blocking decisions are logged as dry-run notices instead of throwing. */
    private boolean dryRun = false;

    /** Enable {@code GUARD_READ_ONLY} for read-only connections. */
    private boolean readOnly = false;

    /** Enable strict interior-semicolon checking on {@code GUARD_MULTI_STATEMENT}. */
    private boolean strictSemicolon = false;

    /** Minimum severity delivered by {@code FindingPublisher}. */
    private Severity minSeverity = Severity.INFO;

    /** Minimum interval between identical log lines; zero disables throttling. */
    private Duration logThrottle = Duration.ofMinutes(1);

    /** Per-rule mode overrides keyed by rule ID (for example {@code GUARD_WRITE_WITHOUT_WHERE}). */
    private Map<String, Mode> rules = new HashMap<>();

    /** Lint-specific thresholds. */
    private Lint lint = new Lint();

    /** Schema metadata extraction and caching settings. */
    private Metadata metadata = new Metadata();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Mode getDefaultMode() {
        return defaultMode;
    }

    public void setDefaultMode(Mode defaultMode) {
        this.defaultMode = defaultMode;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    public boolean isStrictSemicolon() {
        return strictSemicolon;
    }

    public void setStrictSemicolon(boolean strictSemicolon) {
        this.strictSemicolon = strictSemicolon;
    }

    public Severity getMinSeverity() {
        return minSeverity;
    }

    public void setMinSeverity(Severity minSeverity) {
        this.minSeverity = minSeverity;
    }

    public Duration getLogThrottle() {
        return logThrottle;
    }

    public void setLogThrottle(Duration logThrottle) {
        this.logThrottle = logThrottle;
    }

    public Map<String, Mode> getRules() {
        return rules;
    }

    public void setRules(Map<String, Mode> rules) {
        this.rules = rules;
    }

    public Lint getLint() {
        return lint;
    }

    public void setLint(Lint lint) {
        this.lint = lint;
    }

    public Metadata getMetadata() {
        return metadata;
    }

    public void setMetadata(Metadata metadata) {
        this.metadata = metadata;
    }

    public static class Lint {

        /** Maximum {@code OFFSET} allowed before {@code LINT_LARGE_OFFSET} warns. */
        private long largeOffset = LargeOffsetRule.DEFAULT_MAX_OFFSET;

        public long getLargeOffset() {
            return largeOffset;
        }

        public void setLargeOffset(long largeOffset) {
            this.largeOffset = largeOffset;
        }
    }

    public static class Metadata {

        /** Whether to extract PostgreSQL schema/index metadata for index-aware lint rules. */
        private boolean enabled = true;

        /** Cache TTL for extracted table metadata. */
        private Duration cacheTtl = JdbcMetadataExtractor.DEFAULT_CACHE_TTL;

        /** Maximum number of tables cached in memory. */
        private long maxCacheSize = JdbcMetadataExtractor.DEFAULT_MAX_CACHE_SIZE;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl;
        }

        public long getMaxCacheSize() {
            return maxCacheSize;
        }

        public void setMaxCacheSize(long maxCacheSize) {
            this.maxCacheSize = maxCacheSize;
        }
    }
}
