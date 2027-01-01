package reliability;

import java.util.*;
import static reliability.Analysis.*;

final class Fixtures {
    record Scenario(String target, String cluster, String service, String id, String status,
                    String message, String changes, String diff) {}
    static final String EAST = "demo-payments · us-east-1";
    static final String WEST = "demo-customer · us-west-2";
    static final String DR = "demo-standby · us-east-2";
    static final String DONE = "ROLLBACK_SUCCESSFUL";
    static final List<Scenario> ALL = List.of(
        new Scenario(EAST,"payments","transaction-api","R102 · Port conflict",DONE,
            "Address already in use. Liquibase update has been successful","addColumn","Container entrypoint changed"),
        new Scenario(EAST,"payments","transaction-api","R101 · Partial migration","ROLLBACK_FAILED",
            "liquibase.exception.MigrationFailedException","dropColumn","Image changed"),
        new Scenario(EAST,"payments","transaction-api","R100 · Missing column",DONE,
            "Column merchant_ref does not exist","renameColumn","Image changed"),
        new Scenario(EAST,"payments","ledger-worker","R87 · JVM heap","ROLLBACK_IN_PROGRESS",
            "java.lang.OutOfMemoryError","","Memory limit changed"),
        new Scenario(EAST,"payments","ledger-worker","R86 · Image unavailable",DONE,
            "CannotPullContainerError","","Image changed"),
        new Scenario(WEST,"customers","profile-api","R77 · Destructive SQL",DONE,
            "Liquibase update has been successful","ALTER TABLE example DROP COLUMN legacy_id","Image changed"),
        new Scenario(WEST,"customers","profile-api","R76 · Readiness",DONE,
            "Failed health checks","","Port mapping changed"),
        new Scenario(WEST,"search","search-worker","R20 · Missing evidence","STOPPED",
            "","","Image changed"),
        new Scenario(DR,"secondary","transaction-api","R55 · Constraint","SUCCESSFUL",
            "Liquibase update has been successful","addNotNullConstraint","Image changed"),
        new Scenario(DR,"secondary","transaction-api","R54 · Healthy","SUCCESSFUL",
            "Liquibase update has been successful","addColumn","Image changed")
    );

    static List<Scenario> match(Request q) {
        return ALL.stream().filter(x -> x.target().equals(q.target()))
            .filter(x -> q.cluster().isEmpty() || x.cluster().equals(q.cluster()))
            .filter(x -> q.service().isEmpty() || x.service().equals(q.service())).toList();
    }

    static Evidence collect(Request q) {
        var v = match(q).stream().filter(x -> x.id().equals(q.deployment())).findFirst().orElseThrow();
        Set<String> signals = new LinkedHashSet<>();
        classify(v.message(),signals);
        if (!q.mode().equals("application")) {
            signals.addAll(scan(v.changes()));
            signals.addAll(scan(q.changelog()));
        }
        String active = v.status().equals(DONE) ? "v1" : v.status().equals("SUCCESSFUL") ? "v2" : "Unverified";
        return new Evidence(v.status(),"v1","v2",active,List.of(v.diff()),signals,
            v.message().isBlank() ? List.of("No logs in this sample") : List.of());
    }
}
