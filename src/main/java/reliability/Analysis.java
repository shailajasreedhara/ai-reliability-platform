package reliability;

import java.util.*;

final class Analysis {
    record Request(String target, String cluster, String service, String deployment,
                   String mode, int minutes, String changelog, boolean ai) {}

    record Evidence(String status, String previous, String candidate, String current,
                    List<String> differences, Set<String> signals, List<String> gaps) {}

    record Finding(String cause, String application, String database, List<String> checks) {}

    // Accept text as inert input. No XML entities, includes or SQL are ever executed.
    static Set<String> scan(String text) {
        Set<String> result = new LinkedHashSet<>();
        if (text == null || text.isBlank()) return result;
        result.add("CHANGELOG_SUPPLIED");
        String flat = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", "");
        if (flat.matches(".*(dropcolumn|droptable|deletefrom|truncate|dropnotnull|dropprimarykey|dropforeignkey|deletewhere).*"))
            result.add("POSSIBLE_DATA_LOSS");
        if (flat.matches(".*(renamecolumn|renametable|modifydatatype|altercolumn|addnotnullconstraint|setnotnull|adduniqueconstraint).*"))
            result.add("COMPATIBILITY_RISK");
        if (flat.contains("addcolumn")) result.add("COLUMN_ADDED");
        if (result.size() == 1) result.add("UNCLASSIFIED_CHANGE");
        return result;
    }

    // Only fixed signal names leave the log collector.
    static void classify(String text, Set<String> signals) {
        String line = text.toLowerCase(Locale.ROOT);
        if (line.contains("address already in use") || line.contains("port is already allocated"))
            signals.add("PORT_CONFLICT");
        if (line.contains("outofmemory") || line.contains("out of memory"))
            signals.add("MEMORY_PRESSURE");
        if (line.contains("health check failed") || line.contains("failed health checks"))
            signals.add("HEALTH_CHECK_FAILED");
        if (line.contains("cannotpullcontainererror")) signals.add("IMAGE_PULL_FAILED");
        if (line.contains("unknown column") || line.matches(".*column .*does not exist.*"))
            signals.add("SCHEMA_ERROR");
        if (line.contains("migrationfailedexception") || line.contains("liquibase.exception")
                || line.contains("liquibase update failed")) signals.add("MIGRATION_ERROR");
        if (line.contains("liquibase") && line.contains("update has been successful"))
            signals.add("UPDATE_LOG_FOUND");
    }

    static Finding evaluate(String mode, Evidence data) {
        boolean app = !mode.equals("database"), db = !mode.equals("application");
        Set<String> s = data.signals();
        List<String> checks = new ArrayList<>();
        String service = "Outside scope", database = "Outside scope", cause = "Insufficient evidence";
        if (app) {
            service = switch (data.status()) {
                case "ROLLBACK_SUCCESSFUL" -> "AWS reports rollback complete";
                case "ROLLBACK_FAILED" -> "Escalate failed recovery";
                case "ROLLBACK_IN_PROGRESS", "ROLLBACK_REQUESTED" -> "Wait for AWS recovery";
                case "SUCCESSFUL" -> "Deployment succeeded";
                default -> "Verify controller state";
            };
            if (s.contains("PORT_CONFLICT")) {
                cause = "Possible port conflict";
                checks.add("Compare the entrypoint, process count and port bindings for both revisions.");
            } else if (s.contains("MEMORY_PRESSURE")) {
                cause = "Possible memory exhaustion";
                checks.add("Compare the JVM heap and container memory limit with peak usage.");
            } else if (s.contains("IMAGE_PULL_FAILED")) {
                cause = "Image pull failed";
                checks.add("Verify the image digest, registry connectivity and task execution role.");
            } else if (s.contains("HEALTH_CHECK_FAILED")) {
                cause = "Health check failed";
                checks.add("Check the readiness path, target port and startup grace period.");
            }
            checks.add("Verify the serving revision, traffic routing and a business read/write check.");
        }
        if (db) {
            if (s.contains("MIGRATION_ERROR") || s.contains("SCHEMA_ERROR")) {
                database = "Hold for DBA review";
                cause = "Migration or schema error observed";
                checks.add("Compare the actual schema and Liquibase history before retrying any change.");
            } else if (s.contains("POSSIBLE_DATA_LOSS") || s.contains("COMPATIBILITY_RISK")) {
                database = "Review compatibility risk";
                checks.add("Check all active writers, affected data and the inverse SQL with the database owner.");
            } else if (s.contains("UPDATE_LOG_FOUND") && data.status().equals("ROLLBACK_SUCCESSFUL")
                    && s.contains("COLUMN_ADDED") && !s.contains("UNCLASSIFIED_CHANGE") && data.gaps().isEmpty()) {
                database = "Consider retaining the schema";
            } else database = "Insufficient database evidence";
            checks.add("Match changesets to this release and test the previous reader against new writes.");
        }
        if (!data.gaps().isEmpty()) checks.add("Resolve evidence gaps before deciding on recovery.");
        return new Finding(cause, service, database, checks);
    }
}
