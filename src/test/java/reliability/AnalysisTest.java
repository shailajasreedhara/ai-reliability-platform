package reliability;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static reliability.Analysis.*;

class AnalysisTest {
    @Test void allSamplesResolve() {
        assertEquals(10,Fixtures.ALL.size());
        for (var v : Fixtures.ALL) {
            var q = new Request(v.target(),v.cluster(),v.service(),v.id(),"combined",30,"",false);
            var e = Fixtures.collect(q);
            assertEquals(v.status(),e.status());
            assertFalse(evaluate(q.mode(),e).checks().isEmpty());
        }
    }

    @Test void rollbackDoesNotProveDatabaseRecovery() {
        var e = new Evidence("ROLLBACK_SUCCESSFUL","1","2","1",List.of(),
            Set.of("SCHEMA_ERROR","UPDATE_LOG_FOUND"),List.of());
        assertEquals("Hold for DBA review",evaluate("combined",e).database());
        assertEquals("Outside scope",evaluate("database",e).application());
        assertEquals("Outside scope",evaluate("application",e).database());
    }

    @Test void incompleteEvidenceBlocksRetentionSuggestion() {
        var e = new Evidence("ROLLBACK_SUCCESSFUL","1","2","1",List.of(),
            Set.of("COLUMN_ADDED","UPDATE_LOG_FOUND"),List.of("Partial logs"));
        assertEquals("Insufficient database evidence",evaluate("combined",e).database());
    }

    @Test void flagsDestructiveAndBreakingChanges() {
        assertTrue(scan("ALTER TABLE t DROP COLUMN old").contains("POSSIBLE_DATA_LOSS"));
        assertTrue(scan("<renameColumn />").contains("COMPATIBILITY_RISK"));
        assertTrue(scan("customChange").contains("UNCLASSIFIED_CHANGE"));
    }

    @Test void rejectsWrongIdentityAndOptionInjection() {
        var target = AwsCli.parse("test:111111111111:Audit:us-east-1");
        var id = AwsCli.JSON.createObjectNode().put("Account",target.account())
            .put("Arn","arn:aws:sts::111111111111:assumed-role/AWSReservedSSO_Audit_12345678abcdef01/session");
        target.verify(id);
        assertThrows(SecurityException.class,()->target.verify(id.put("Account","222222222222")));
        id.put("Account",target.account()).put("Arn",id.get("Arn").asText().replace("Audit","Admin"));
        assertThrows(SecurityException.class,()->target.verify(id));
        assertThrows(IllegalArgumentException.class,()->AwsCli.name("--debug"));
    }

    @Test void changesOmitCommandValues() throws Exception {
        var task = AwsCli.JSON.readTree("{\"containerDefinitions\":[{\"name\":\"api\",\"command\":[\"private\"]}]}");
        var changes = new ArrayList<String>();
        AwsCli.compare(task,AwsCli.JSON.readTree(task.toString().replace("private","other")),changes);
        assertEquals(List.of("api · command changed"),changes);
    }
}
