package health.emrys.afon.cdk;

import io.cdktn.cdktn.ITerraformDependable;
import io.cdktn.providers.kubernetes.job_v1.JobV1;
import io.cdktn.providers.kubernetes.job_v1.JobV1Metadata;
import io.cdktn.providers.kubernetes.job_v1.JobV1Spec;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplate;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateMetadata;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpec;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecContainer;
import io.cdktn.providers.kubernetes.job_v1.JobV1SpecTemplateSpecContainerEnv;
import io.cdktn.providers.kubernetes.job_v1.JobV1Timeouts;
import software.constructs.Construct;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Creates the Job checking that a database can be reached from inside the cluster, which what needs the database depends on, so that a
 * database that does not admit the cluster's egress IP fails the deployment within minutes, rather than leaving the pods waiting for
 * it.  There is one per host and port of a stack.  A check that failed is made again by the next apply, and one that passed is made
 * again only if what it checks, or the egress IP, changes.  {@code manage-stack} explains a failed one from its log.
 */
public final class DatabaseChecker {

    /** What the name of the Job, and so of its pod, begins with. */
    public static final String NAME_PREFIX = "database-check-";

    /** The env vars of the Job that say what it checks and, if known when deploying, the address the cluster egresses from. */
    public static final String HOST_ENV      = "PGHOST";
    public static final String PORT_ENV      = "PGPORT";
    public static final String EGRESS_IP_ENV = "EGRESS_IP";

    /** How long the database is tried for, which allows for the network of a new cluster to settle. */
    static final int SECONDS = 180;

    // no shell variables in braces, which tofu would take as its own interpolation
    private static final String SCRIPT = String.join(
        "\n",
        "deadline=$(($(date +%s) + " + SECONDS + "))",
        "until answer=$(pg_isready -h \"$PGHOST\" -p \"$PGPORT\" -t 5 2>&1); do",
        "  if [ \"$(date +%s)\" -ge \"$deadline\" ]; then",
        "    echo \"not reachable after " + SECONDS + "s: $answer\"",
        "    exit 1",
        "  fi",
        "  echo \"waiting: $answer\"",
        "  sleep 5",
        "done",
        "echo \"reachable: $answer\"");

    private DatabaseChecker() {
    }

    /** @return the name of the Job checking the database at the host and port */
    public static String name(String host, int port) {
        String digest = UUID.nameUUIDFromBytes((host + ":" + port).getBytes(StandardCharsets.UTF_8)).toString();
        return NAME_PREFIX + digest.substring(0, 8);
    }

    /**
     * @param stack        the scope of the stack, which holds the check, so that it is made once however many depend on it
     * @param dependencies what the cluster needs before it can run a pod that reaches outside it
     * @param egressIp     the address the cluster egresses from, or empty if it is not known when deploying
     * @return the Job checking the database at the host and port, to depend on
     */
    static ITerraformDependable of(Construct stack, List<? extends ITerraformDependable> dependencies, String host, int port,
                                   String egressIp, DockerImageResolver images) {
        String name = name(host, port);
        if (stack.getNode().tryFindChild(name) instanceof JobV1 check) {
            return check;
        }
        JobV1SpecTemplateSpecContainer container = JobV1SpecTemplateSpecContainer
            .builder()
            .name("check")
            .image(images.postgresAlpine())
            .command(List.of("sh", "-c", SCRIPT))
            .env(List.of(env(HOST_ENV, host), env(PORT_ENV, String.valueOf(port)), env(EGRESS_IP_ENV, egressIp)))
            .build();
        return JobV1.Builder.create(stack, name)
                            .dependsOn(dependencies)
                            // the check itself, and the pull of its image
                            .timeouts(JobV1Timeouts.builder().create("8m").build())
                            .metadata(JobV1Metadata.builder().name(name).namespace("default").build())
                            .spec(JobV1Spec.builder()
                                           // the script retries, and the pod of the one attempt keeps the log that explains a failure
                                           .backoffLimit(0)
                                           .template(JobV1SpecTemplate.builder()
                                                                      .metadata(JobV1SpecTemplateMetadata.builder()
                                                                                                         .labels(Map.of("app", name))
                                                                                                         .build())
                                                                      .spec(JobV1SpecTemplateSpec.builder()
                                                                                                 .restartPolicy("Never")
                                                                                                 .container(List.of(container))
                                                                                                 .build())
                                                                      .build())
                                           .build())
                            .build();
    }

    private static JobV1SpecTemplateSpecContainerEnv env(String name, String value) {
        return JobV1SpecTemplateSpecContainerEnv.builder().name(name).value(value).build();
    }
}
