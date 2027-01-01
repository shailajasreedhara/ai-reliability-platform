package reliability;

import java.time.Instant;
import java.util.*;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import static reliability.Analysis.*;

@SpringBootApplication
@RestController
public class Application {
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(Application.class);
        app.setDefaultProperties(Map.of("server.address","127.0.0.1"));
        app.run(args);
    }

    final Map<String,AwsCli> targets = new LinkedHashMap<>();
    final boolean model = System.getenv("RELIABILITY_AI")!=null && System.getenv("RELIABILITY_MODEL")!=null;

    public Application() {
        String config = System.getenv("RELIABILITY_TARGETS");
        if (config!=null && !config.isBlank()) for (String spec : config.split(",")) {
            var aws = AwsCli.parse(spec.trim());
            if (targets.put(aws.label(),aws)!=null) throw new IllegalArgumentException("Duplicate target");
        }
    }

    @PostMapping(value="/api/{action}", consumes="application/json",headers="X-Desk=local")
    Object handle(@PathVariable String action, @RequestBody Request q, @RequestHeader("Host") String host) {
        if (!host.matches("(localhost|127[.]0[.]0[.]1)(:[0-9]+)?")) throw new SecurityException();
        if ("targets".equals(action)) return Map.of("demo",Fixtures.ALL.stream().map(Fixtures.Scenario::target)
            .distinct().toList(),"live",targets.keySet(),"model",model);
        var aws = targets.get(q.target());
        if (aws!=null) aws.verify(aws.run("sts","get-caller-identity"));
        else if (Fixtures.match(q).isEmpty()) throw new IllegalArgumentException();
        if (!"analyze".equals(action)) {
            if (aws!=null) return aws.options(action,q);
            return Fixtures.match(q).stream().map(x -> switch(action) {
                case "clusters" -> x.cluster();
                case "services" -> x.service();
                case "deployments" -> x.id();
                default -> throw new IllegalArgumentException();
            }).distinct().toList();
        }
        if (!Set.of("combined","database","application").contains(q.mode()) ||
            q.minutes()<1 || q.minutes()>120 || q.cluster().isBlank() || q.service().isBlank() ||
            (q.changelog()!=null && q.changelog().length()>131072)) throw new IllegalArgumentException();
        Evidence e = aws==null ? Fixtures.collect(q) : aws.collect(q);
        String ai = "";
        if (q.ai() && model) {
            try { ai = AwsCli.parse(System.getenv("RELIABILITY_AI")).explain(e,q.mode()); }
            catch (Exception ex) { ai = "Model unavailable. The rule-based findings are still available."; }
        }
        return Map.of("generated",Instant.now().toString(),"demo",aws==null,"target",q.target(),
            "cluster",q.cluster(),"service",q.service(),"deployment",q.deployment(),"mode",q.mode(),
            "minutes",q.minutes(),"evidence",e,"result",Map.of("finding",evaluate(q.mode(),e),"ai",ai));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<String> failure(Exception ex) {
        return ResponseEntity.badRequest().body(ex instanceof SecurityException ?
            "Account, role, host or deployment mismatch. Request stopped." :
            "Request failed. Check the selection, CLI version, SSO login and read permissions.");
    }
}
