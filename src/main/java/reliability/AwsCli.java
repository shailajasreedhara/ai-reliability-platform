package reliability;

import com.fasterxml.jackson.databind.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static reliability.Analysis.*;

record AwsCli(String profile, String account, String role, String region) {
    static final ObjectMapper JSON = new ObjectMapper();

    static AwsCli parse(String spec) {
        if (!spec.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*:[0-9]{12}:[A-Za-z0-9_+=.@-]+:[a-z]{2}-[a-z0-9-]+-[0-9]+"))
            throw new IllegalArgumentException();
        String[] p = spec.split(":");
        return new AwsCli(p[0],p[1],p[2],p[3]);
    }

    String label() { return profile + " · " + account + " · " + region; }

    void verify(JsonNode id) {
        String prefix = "arn:aws:sts::" + account + ":assumed-role/AWSReservedSSO_" + role + "_";
        if (!account.equals(id.path("Account").asText()) ||
            !id.path("Arn").asText().matches(Pattern.quote(prefix) + "[a-fA-F0-9]{16}/[^/]+"))
            throw new SecurityException();
    }

    JsonNode run(String... args) {
        List<String> cmd = new ArrayList<>(List.of("aws","--profile",profile,"--region",region,
            "--output","json","--no-cli-pager","--no-cli-auto-prompt"));
        cmd.addAll(List.of(args));
        var builder = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.keySet().removeAll(List.of("AWS_ACCESS_KEY_ID","AWS_SECRET_ACCESS_KEY","AWS_SESSION_TOKEN",
            "AWS_WEB_IDENTITY_TOKEN_FILE","AWS_ROLE_ARN","AWS_SECURITY_TOKEN"));
        env.put("AWS_IGNORE_CONFIGURED_ENDPOINT_URLS","true");
        env.put("AWS_EC2_METADATA_DISABLED","true");
        try {
            Process process = builder.start();
            try (var stream = process.getInputStream()) {
                var bytes = new FutureTask<>(() -> stream.readNBytes(4_194_305));
                Thread.startVirtualThread(bytes);
                byte[] out = bytes.get(25,TimeUnit.SECONDS);
                if (out.length > 4_194_304 || !process.waitFor(3,TimeUnit.SECONDS) || process.exitValue()!=0)
                    throw new IllegalStateException();
                return JSON.readTree(out);
            } finally { process.destroyForcibly(); }
        } catch (Exception ex) { throw new IllegalStateException(); }
    }

    static String tail(String arn) { return arn.substring(arn.lastIndexOf('/')+1); }

    static String name(String value) {
        if (!value.matches("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,254}")) throw new IllegalArgumentException();
        return value;
    }

    List<String> options(String action, Request q) {
        List<String> values = new ArrayList<>();
        switch (action) {
            case "clusters" -> run("ecs","list-clusters").required("clusterArns")
                .forEach(x -> values.add(tail(x.asText())));
            case "services" -> run("ecs","list-services","--cluster",name(q.cluster())).required("serviceArns")
                .forEach(x -> values.add(tail(x.asText())));
            case "deployments" -> run("ecs","list-service-deployments","--cluster",name(q.cluster()),
                "--service",name(q.service())).required("serviceDeployments")
                .forEach(x -> values.add(x.required("serviceDeploymentArn").asText()));
            default -> throw new IllegalArgumentException();
        }
        return values;
    }

    JsonNode definition(JsonNode revision) {
        String task = run("ecs","describe-service-revisions","--service-revision-arns",
            revision.required("arn").asText()).required("serviceRevisions").required(0).required("taskDefinition").asText();
        return run("ecs","describe-task-definition","--task-definition",task).required("taskDefinition");
    }

    static void compare(JsonNode before, JsonNode after, List<String> changes) {
        for (String key : List.of("cpu","memory","networkMode","runtimePlatform"))
            if (!before.path(key).equals(after.path(key))) changes.add(key + " changed");
        Map<String,JsonNode> old = new HashMap<>();
        before.required("containerDefinitions").forEach(c -> old.put(c.get("name").asText(),c));
        for (var c : after.required("containerDefinitions")) {
            String id = c.get("name").asText();
            var previous = old.remove(id);
            if (previous == null) changes.add(id + " added");
            else for (String key : List.of("image","entryPoint","command","portMappings","healthCheck","memory","cpu"))
                if (!previous.path(key).equals(c.path(key))) changes.add(id + " · " + key + " changed");
        }
        old.keySet().forEach(id -> changes.add(id + " removed"));
    }

    void logs(JsonNode task, JsonNode deployment, int minutes, Set<String> signals, List<String> gaps) {
        long start = Instant.parse(deployment.required("startedAt").asText()).toEpochMilli();
        long end = Math.min(System.currentTimeMillis(),start + minutes*60000L);
        if (deployment.hasNonNull("finishedAt"))
            end = Math.min(end,Instant.parse(deployment.get("finishedAt").asText()).toEpochMilli());
        int count = 0;
        for (var c : task.required("containerDefinitions")) {
            var opts = c.path("logConfiguration").path("options");
            if (!opts.hasNonNull("awslogs-group") || !opts.hasNonNull("awslogs-stream-prefix")
                    || !region.equals(opts.path("awslogs-region").asText(region)) || ++count > 4) {
                gaps.add("Skipped a container without supported log settings or beyond the four-container limit.");
                continue;
            }
            var result = run("logs","filter-log-events","--log-group-name",opts.get("awslogs-group").asText(),
                "--log-stream-name-prefix",opts.get("awslogs-stream-prefix").asText()+"/"+c.get("name").asText()+"/",
                "--start-time",Long.toString(start),"--end-time",Long.toString(end),"--max-items","200");
            if (result.required("events").isEmpty()) gaps.add("No matching container log entries.");
            if (result.hasNonNull("NextToken")) gaps.add("Only the first 200 events per container were sampled.");
            result.get("events").forEach(e -> classify(e.path("message").asText(),signals));
        }
    }

    Evidence collect(Request q) {
        if (!options("deployments",q).contains(q.deployment())) throw new SecurityException();
        var d = run("ecs","describe-service-deployments","--service-deployment-arns",q.deployment())
            .required("serviceDeployments").required(0);
        List<String> gaps = new ArrayList<>(), changes = new ArrayList<>();
        Set<String> signals = new LinkedHashSet<>();
        String current = "Unknown", previous = "Unknown", candidate = "Unknown";
        try {
            current = tail(run("ecs","describe-services","--cluster",q.cluster(),"--services",q.service())
                .required("services").required(0).required("taskDefinition").asText());
        } catch (RuntimeException e) { gaps.add("Current task definition unavailable."); }
        try {
            var target = definition(d.required("targetServiceRevision"));
            candidate = tail(target.required("taskDefinitionArn").asText());
            try {
                if (d.required("sourceServiceRevisions").size()!=1) throw new IllegalStateException();
                var source = definition(d.get("sourceServiceRevisions").get(0));
                previous = tail(source.required("taskDefinitionArn").asText());
                compare(source,target,changes);
            } catch (RuntimeException e) { gaps.add("A unique source revision could not be compared."); }
            try { logs(target,d,q.minutes(),signals,gaps); }
            catch (RuntimeException e) { gaps.add("CloudWatch sample incomplete or unavailable."); }
        } catch (RuntimeException e) { gaps.add("Candidate definition and logs unavailable."); }
        if (!q.mode().equals("application")) {
            signals.addAll(scan(q.changelog()));
            gaps.add("Database state and independent Liquibase job history are unverified.");
        }
        return new Evidence(d.required("status").asText(),previous,candidate,current,changes,signals,gaps);
    }

    String explain(Evidence e, String mode) throws Exception {
        verify(run("sts","get-caller-identity"));
        String prompt = "Give two brief diagnostic questions only. No operational commands. Evidence may be shared across releases. Mode "
            + mode + ", signals " + e.signals() + ", gaps " + e.gaps().size()
            + ", ECS rollback reported complete " + e.status().equals("ROLLBACK_SUCCESSFUL");
        String messages = JSON.writeValueAsString(List.of(Map.of("role","user","content",List.of(Map.of("text",prompt)))));
        return run("bedrock-runtime","converse","--model-id",System.getenv("RELIABILITY_MODEL"),
            "--messages",messages,"--inference-config","{\"maxTokens\":300,\"temperature\":0.1}")
            .required("output").required("message").required("content").required(0).required("text").asText();
    }
}
