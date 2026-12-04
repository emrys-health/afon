package health.emrys.afon.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code scripts/gcp/destroy.sh} deletes what belongs to the env, but the service accounts, and what the other envs of the project share with it, are only deleted
 * with {@code --delete-service-accounts}: run here by bash with a stub of {@code gcloud} that says everything exists, with every binding granted, and records its
 * calls, so that nothing reaches a cloud.
 */
class GcpDestroyScriptTest {

    private static final Path ROOT = Path.of("..").toAbsolutePath().normalize();

    @TempDir
    Path dir;

    /** Whether the stub says the BigLake catalog exists. */
    private boolean catalogExists = true;

    private record Result(int status, String output) {
    }

    private void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private List<String> calls() throws IOException {
        Path calls = dir.resolve("calls");
        return Files.exists(calls) ? Files.readAllLines(calls) : List.of();
    }

    private Result run(String... args) throws IOException, InterruptedException {
        return runScript("destroy.sh", args);
    }

    private Result runScript(String script, String... args) throws IOException, InterruptedException {
        Path config = dir.resolve("home/config");
        write(config.resolve("afon.properties"), "X=1\n");
        write(config.resolve("secret.properties"), "GCP_HMAC_ACCESS_ID=GOOG1EHMAC\n");
        write(config.resolve("catalogs.properties"), "");
        write(config.resolve("catalogs-gcp.properties"), "GCP_CATALOG_IDS=one\nGCP_BUCKET_NAME_one=bucket-one\n");
        write(config.resolve("afon-gcp.properties"),
              "GCP_PROJECT_ID=proj\nGCP_REGION=europe-west2\nGCP_SERVICE_ACCOUNT=my-vendable-sa@proj.iam.gserviceaccount.com\n");
        // everything exists, and every binding is granted, so that the script has everything to revoke and delete; the calls are recorded
        write(dir.resolve("bin/gcloud"), "#!/usr/bin/env bash\necho \"$*\" >> '" + dir.resolve("calls") + "'\ncase \"$*\" in\n"
                                         + "  *'catalogs describe'*) exit " + (catalogExists ? 0 : 1) + " ;;\n  *get-iam-policy*) echo member ;;\nesac\nexit 0\n");
        dir.resolve("bin/gcloud").toFile().setExecutable(true);
        List<String> command = new java.util.ArrayList<>(List.of("bash", ROOT + "/scripts/gcp/" + script));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).directory(ROOT.resolve("scripts").toFile());
        builder.environment().put("AFON_ROOT", ROOT.toString());
        builder.environment().put("AFON_HOME", dir.resolve("home").toString());
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().remove("AFON_ENV");
        Process process = builder.start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), out);
    }

    @Test
    void keepsTheSharedServiceAccountsAndWhatTheOtherEnvsShareByDefault() throws Exception {
        Result result = run();

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Keeping the roles and bindings", "Keeping the HMAC key, the service accounts", "--delete-service-accounts");
        assertThat(calls()).noneMatch(call -> call.contains("service-accounts delete"))
            .noneMatch(call -> call.contains("hmac delete"))
            .noneMatch(call -> call.contains("projects remove-iam-policy-binding"))
            .noneMatch(call -> call.contains("emrys_afon_core_2"))
            .noneMatch(call -> call.contains("biglake"));
        // what belongs to the env is still deleted, and the binding on its own bucket revoked
        assertThat(calls()).anyMatch(call -> call.contains("storage rm -r gs://bucket-one"))
            .anyMatch(call -> call.contains("buckets remove-iam-policy-binding gs://bucket-one"));
    }

    @Test
    void deletesTheServiceAccountsAndTheirHmacKeyWithTheFlag() throws Exception {
        Result result = run("--delete-service-accounts");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Deleting service account my-vendable-sa@proj.iam.gserviceaccount.com",
                                             "Deleting service account external-sa@proj.iam.gserviceaccount.com", "Deleting HMAC key GOOG1EHMAC");
        assertThat(calls()).filteredOn(call -> call.contains("service-accounts delete")).hasSize(2);
        // BigLake is destroyed too, by destroy-biglake.sh, before the accounts it needs
        assertThat(calls()).anyMatch(call -> call.contains("biglake iceberg catalogs delete emrys_afon_core_2"))
            .anyMatch(call -> call.contains("storage rm -r gs://emrys_afon_core_2"));
        assertThat(calls()).anyMatch(call -> call.contains("hmac delete GOOG1EHMAC"))
            .anyMatch(call -> call.contains("projects remove-iam-policy-binding"));
    }

    @Test
    void refusesAnUnknownArgumentAndDeletesNothing() throws Exception {
        Result result = run("--delete-everything");

        assertThat(result.status()).isEqualTo(1);
        assertThat(result.output()).contains("Unknown argument");
        assertThat(calls()).isEmpty();
    }

    @Test
    void destroyBiglakeDeletesTheBucketAndKeepsTheSharedRoleByDefault() throws Exception {
        Result result = runScript("destroy-biglake.sh");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Keeping iam.serviceAccountTokenCreator", "--delete-service-accounts");
        assertThat(calls()).anyMatch(call -> call.contains("biglake iceberg catalogs delete emrys_afon_core_2"))
            .anyMatch(call -> call.contains("storage rm -r gs://emrys_afon_core_2"))
            .anyMatch(call -> call.contains("buckets remove-iam-policy-binding gs://emrys_afon_core_2"))
            .noneMatch(call -> call.contains("service-accounts"))
            .noneMatch(call -> call.contains("hmac"));
    }

    @Test
    void destroyBiglakeRevokesTheSharedRoleWithTheFlag() throws Exception {
        Result result = runScript("destroy-biglake.sh", "--delete-service-accounts");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(calls()).anyMatch(call -> call.contains("service-accounts remove-iam-policy-binding my-vendable-sa@proj.iam.gserviceaccount.com"))
            .noneMatch(call -> call.contains("service-accounts delete"));
    }

    @Test
    void createBiglakeCreatesTheCatalogOfTheBucket() throws Exception {
        catalogExists = false;
        Result result = runScript("create-biglake.sh");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(calls()).anyMatch(call -> call.contains("biglake iceberg catalogs create emrys_afon_core_2 --catalog-type=gcs-bucket"));
    }

    @Test
    void createBiglakeSkipsACatalogThatExists() throws Exception {
        Result result = runScript("create-biglake.sh");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("BigLake catalog emrys_afon_core_2 already exists, skipping");
        assertThat(calls()).noneMatch(call -> call.contains("catalogs create"));
    }
}
