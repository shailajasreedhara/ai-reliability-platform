# AI Reliability Platform

**An on-demand review desk for ECS application rollbacks and Liquibase recovery decisions.** Java 21 · Spring Boot · React · TypeScript · AWS CLI v2 · optional Amazon Bedrock

A deployment fails after a migration. ECS returns to the previous task definition. Can the old application still read rows written by the new version? This project separates what ECS reports from what a database owner still needs to verify.

![Synthetic port conflict showing independent application and schema findings](dashboard.png)

## Run the demo

Use JDK 21, Maven 3.9+ and Node.js 22.12+ with npm. Run from the project root.

```sh
(cd ui && npm ci && npm run build)
mvn clean verify
java -jar target/ai-reliability-platform.jar
```

Open [the local dashboard](http://127.0.0.1:8080). Select **Analyze deployment**. The ten built-in scenarios work offline after the build. No AWS account or model is required.

| Try this deployment | What to investigate |
| --- | --- |
| payments / transaction-api / R102 | A port conflict follows an additive migration. Check old readers and new writes before leaving the schema in place. |
| payments / transaction-api / R101 | Both migration and rollback show errors. Escalate to the application and database owners. |
| customers / profile-api / R77 | ECS reports recovery after a column drop. Review lost data separately. |
| search / search-worker / R20 | Missing logs leave the cause unresolved. |

## Connect read-only AWS accounts

Use a recent AWS CLI v2 with ECS service deployment and revision commands. Configure named IAM Identity Center profiles on the workstation. Replace the synthetic values below with approved profile names, account IDs, permission set names and regions.

```sh
aws configure sso --profile payments-view
aws configure sso --profile customer-view
aws sso login --profile payments-view
aws sso login --profile customer-view

export RELIABILITY_TARGETS='payments-view:111111111111:ReleaseView:us-east-1,customer-view:222222222222:ReleaseView:us-west-2'
java -jar target/ai-reliability-platform.jar
```

Select a live account, then the cluster, service and deployment. Changing a selector reads the dependent lists. **Analyze deployment** starts a single review. Repeat a profile with another region to inspect the same account elsewhere. Reauthenticate from the terminal when the session expires.

Each live request checks the STS account and assumed IAM Identity Center role against the configured target. This matches the role name and cannot verify its effective permissions. Have an administrator restrict the permission set to the following reads and approved resources. Use a trusted local CLI and profile configuration. Only commercial AWS partition role ARNs are supported.

| Purpose | Actions |
| --- | --- |
| Identity | sts:GetCallerIdentity |
| Discovery | ecs:ListClusters, ecs:ListServices, ecs:ListServiceDeployments |
| Release evidence | ecs:DescribeServices, ecs:DescribeServiceDeployments, ecs:DescribeServiceRevisions, ecs:DescribeTaskDefinition |
| Container logs | logs:FilterLogEvents on approved log groups |

Keep the app bound to loopback on a single-user workstation. It has no multi-user authentication. The browser never receives AWS credentials. Task definitions and logs may contain sensitive values and are processed in memory. Exported JSON includes resource identifiers and findings. Keep reports private. No database password, Secrets Manager read, service update, task execution or DBA role is needed.

## How the review works

1. Resolve the chosen native ECS deployment and compare one source revision with the candidate. Report changed field names and the service's current task definition. A later deployment can change that value.
2. Sample up to 200 CloudWatch events per supported container, up to four containers, from deployment start until the earliest of finish, the selected cutoff or now. Same-region awslogs groups need a stream prefix. Multiple revisions can share that prefix. Startup failures before a container logs anything may be invisible.
3. Optionally add a local SQL, XML, YAML or JSON changelog excerpt up to 128 KiB. The scanner looks for text patterns and never executes changesets or follows includes. Comments, custom changes, constraints and mixed migrations can produce false positives or omissions. Demo uploads supplement the scenario.
4. Show separate application and database findings. The selected mode scopes the findings. Database-only reviews still use ECS context. Live reviews always flag the missing database verification. The tool cannot inspect DATABASECHANGELOG, prove a rollback ran, identify who initiated it, or inspect an independent Spinnaker job. CodeDeploy-only deployment IDs are outside scope.
5. Export the snapshot as JSON. No scheduler, recovery endpoint or automatic remediation runs.

## Optional AI questions

Set a separate model profile and an approved Converse-compatible model ID before launching. The model role needs bedrock:InvokeModel scoped to the approved model and any required inference profile resources. Keep inference permissions separate from the read-only ECS profile.

```sh
aws sso login --profile model-review
export RELIABILITY_AI='model-review:333333333333:ModelReview:us-east-1'
export RELIABILITY_MODEL='replace-with-approved-model-id'
```

Opt in per review. Bedrock receives fixed signal labels, review mode, a rollback-complete boolean and the gap count. The prompt excludes raw logs, resource names and changelog contents. Inference can incur charges. Model questions are unverified and cannot modify the rule findings. If invocation fails the deterministic report remains available.

## Independent recovery handoff

For automatic ECS rollback, verify serving traffic and application health first. For a manual rollback, check old-version compatibility before switching traffic. In either case, reconcile release IDs, Liquibase job output, actual changeset history and subsequent writes with the DBA. Review a forward repair, tested inverse changes or isolated restore and data reconciliation as separate options. Route any approved change through a separately authorized recovery pipeline. Verify business transactions and retain the audit record there.

## Verification

GitHub Actions builds the frontend, runs Maven verification and packages the executable JAR. Unit tests use synthetic inputs. Before adopting live mode, validate an approved sandbox deployment, compare the report to the ECS console, test denied logs and a mismatched account, and verify the model's data boundary. No production integration is implied.

[AWS CLI SSO setup](https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-sso.html) · [ECS deployment details](https://docs.aws.amazon.com/cli/latest/reference/ecs/describe-service-deployments.html) · [Bedrock Converse](https://docs.aws.amazon.com/cli/latest/reference/bedrock-runtime/converse.html)
