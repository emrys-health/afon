package health.emrys.afon.ops.steps;

import health.emrys.afon.config.AfonUserProvider;
import health.emrys.afon.config.FileUserProvider;
import health.emrys.afon.config.AfonCatalog;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepOperationsTest {

    @TempDir
    Path cdktfDir;

    private final AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");

    /**
     * The calls to the actions that synthesise the plan of a stack, as {@code <stack-id> with <config id>}, and start it.
     */
    private final List<String> calls = new ArrayList<>();

    private RuntimeException synthesisFailure;

    private RuntimeException startFailure;

    private RuntimeException credentialFailure;

    private String databaseExplanation = "";

    private final StepActions actions = new StepActions() {
        @Override
        protected void synthesiseStack(StackId stackId, AfonPropertyProvider config, AfonUserProvider users) {
            calls.add("synthesise " + stackId + (config == properties ? " with the config of the operations" : " with another config"));
            if (synthesisFailure != null) {
                throw synthesisFailure;
            }
        }

        @Override
        void startStack(StackId stackId, OutputStream outputStream) {
            calls.add("start " + stackId);
            if (startFailure != null) {
                throw startFailure;
            }
        }

        @Override
        protected String explainFailedDatabaseChecks(String tofuOutput, StackId stackId, AfonPropertyProvider config) {
            return databaseExplanation;
        }

        @Override
        void startCluster(StackId stackId, OutputStream outputStream) {
            calls.add("start only the cluster of " + stackId);
            if (startFailure != null) {
                throw startFailure;
            }
        }

        @Override
        void startStackAfterCluster(StackId stackId, OutputStream outputStream) {
            calls.add("start the rest of " + stackId);
        }

        @Override
        protected void giveAppFederatedCredential(StackId stackId) {
            calls.add("give the app the federated credential of " + stackId);
            if (credentialFailure != null) {
                throw credentialFailure;
            }
        }

        @Override
        protected void pushStateToStore(StackId stackId) {
            calls.add("push state of " + stackId);
        }

        @Override
        protected void deleteStateFromStore(StackId stackId) {
            calls.add("delete state of " + stackId);
        }

        @Override
        void deleteStacksIn(AfonCloud cloud, StackFilter filter, OutputStream outputStream, Consumer<StackId> beforeDeleting,
                            Consumer<StackId> afterDeleting) {
            calls.add("delete stacks in " + cloud);
            afterDeleting.accept(StackId.parse("aws-polaris"));
        }

        @Override
        void checkAnswers(String url, String failure) {
            calls.add("check " + url + ": " + failure);
        }

        @Override
        protected void withPortForward(AfonCloud cloud, AfonPropertyProvider config, String podLabel, int podPort,
                                       PortForwardCall call) throws Exception {
            calls.add("port-forward to " + podLabel + ":" + podPort + " of " + cloud);
            call.run("localhost:54321");
        }

        @Override
        protected void withKeyCloakTunnel(AfonCloud cloud, AfonPropertyProvider config, PortForwardCall call) throws Exception {
            calls.add("tunnel to KeyCloak of " + cloud);
            call.run("localhost:12345");
        }

        @Override
        public void configureOidcUsersFor(AfonCloud cloud, String keycloakEndpoint) {
            calls.add("configure OIDC users in " + cloud + " at " + keycloakEndpoint);
        }

        @Override
        public void createCatalogFor(AfonCloud cloud, AfonCatalog catalog, String polarisEndpoint) {
            calls.add("create catalog " + catalog + " in " + cloud + " at " + polarisEndpoint);
        }

        @Override
        public void deleteTableFor(AfonCloud cloud, AfonCatalog catalog, String namespace, String tableName, String polarisEndpoint) {
            calls.add("delete table " + tableName + " of " + catalog + " in " + cloud + " at " + polarisEndpoint);
        }
    };

    private final StepOperations operations = new StepOperations(actions, properties, new FileUserProvider());

    @Test
    void tofuOutputIsOnlyLoggedByDefault() {
        assertThat(operations.tofuOutput()).isNotSameAs(System.out);
    }

    @Test
    void tofuOutputToTheConsoleIsNotDuplicatedByTheLoggerOnTheConsole() {
        properties.setValue(AfonProperty.TOFU_OUTPUT, "console");
        String before = System.getProperty("afon.logging.console");
        try {
            System.setProperty("afon.logging.console", "INFO");
            assertThat(operations.tofuOutput()).isNotSameAs(System.out);
            System.setProperty("afon.logging.console", "OFF");
            assertThat(operations.tofuOutput()).isSameAs(System.out);
        } finally {
            if (before == null) {
                System.clearProperty("afon.logging.console");
            } else {
                System.setProperty("afon.logging.console", before);
            }
        }
    }

    @Test
    void doesNotStoreTheStateByDefault() throws Exception {
        operations.deployStack(StackId.parse("aws-polaris")).getFunction().run();
        operations.deleteStacksIn(StackId.parse("aws-polaris"), "delete", StackFilter.ALL).getFunction().run();

        assertThat(calls).noneMatch(call -> call.contains("state of"));
    }

    @Test
    void storesTheStateAfterADeployAndDeletesItAfterADeleteWhenEnabled() throws Exception {
        properties.setValue(AfonProperty.CDKTF_STORE_ENABLED, "true");

        operations.deployStack(StackId.parse("aws-polaris")).getFunction().run();
        assertThat(calls).containsExactly("synthesise aws-polaris with the config of the operations", "start aws-polaris", "push state of aws-polaris");

        calls.clear();
        operations.deleteStacksIn(StackId.parse("aws-polaris"), "delete", StackFilter.ALL).getFunction().run();
        assertThat(calls).containsExactly("delete stacks in aws", "delete state of aws-polaris");
    }

    @Test
    void deploysTheClusterThenGivesTheCredentialThenDeploysTheRestOfTheStack() throws Exception {
        properties.setValue(AfonProperty.CDKTF_STORE_ENABLED, "true");
        StackId stackId = StackId.parse("azure-polaris");

        operations.deployCluster(stackId).getFunction().run();
        operations.ensureFederatedCredential(stackId).getFunction().run();
        operations.deployStackAfterCluster(stackId).getFunction().run();

        assertThat(calls).containsExactly(
            "synthesise azure-polaris with the config of the operations", "start only the cluster of azure-polaris", "push state of azure-polaris",
            "give the app the federated credential of azure-polaris",
            "start the rest of azure-polaris", "push state of azure-polaris");
        // the last is named as the step that deploys the whole stack, which it takes the place of, and so as the step to resume from
        assertThat(operations.deployStackAfterCluster(stackId).getName()).isEqualTo(operations.deployStack(stackId).getName());
        assertThat(operations.deployCluster(stackId).getName()).isEqualTo("deploy_azure_polaris_cluster");
        assertThat(operations.ensureFederatedCredential(stackId).getName()).isEqualTo("ensure_federated_credential_azure_polaris");
    }

    @Test
    void failsFastSayingWhyWhenTheDeployerMayNotGiveTheCredential() {
        credentialFailure = new IllegalStateException("Authorization_RequestDenied");
        StackId stackId = StackId.parse("azure-polaris");

        assertThatThrownBy(() -> operations.ensureFederatedCredential(stackId).getFunction().run())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("could not give the app the federated credential of the cluster of azure-polaris")
            .hasMessageContaining("must be allowed to change the app registration")
            .hasMessageContaining("afon-cli.sh azure-identity-admin grant")
            .hasMessageContaining("afon-cli.sh azure-identity azure-polaris")
            .hasCause(credentialFailure);
        // and the rest of the stack, which has Polaris, is not deployed: the steps stop here
        assertThat(calls).containsExactly("give the app the federated credential of azure-polaris");
    }

    @Test
    void storesTheStateOfADeployThatFailedButNotOfOneThatFailedToSynthesise() {
        properties.setValue(AfonProperty.CDKTF_STORE_ENABLED, "true");

        startFailure = new IllegalStateException("apply failed");
        assertThatThrownBy(() -> operations.deployStack(StackId.parse("aws-polaris")).getFunction().run()).hasMessage("apply failed");
        assertThat(calls).last().isEqualTo("push state of aws-polaris");

        calls.clear();
        startFailure = null;
        synthesisFailure = new IllegalStateException("bad config");
        assertThatThrownBy(() -> operations.deployStack(StackId.parse("aws-polaris")).getFunction().run()).hasMessage("bad config");
        assertThat(calls).noneMatch(call -> call.contains("state of"));
    }

    @Test
    void aDeployThatFailedOnADatabaseCheckFailsWithTheExplanationAlone() {
        startFailure = new RuntimeException("the whole output of tofu");
        databaseExplanation = "The cluster cannot reach the database";

        assertThatThrownBy(() -> operations.deployStack(StackId.parse("aws-polaris")).getFunction().run())
            .hasMessage(databaseExplanation)
            .hasNoCause();
    }

    @Test
    void stepsCallingPolarisFromThisMachineGoThroughItsDomainNameOrAPortForwardAsConfigured() throws Throwable {
        Step createCatalog = operations.createExternalCatalogFor(AfonCloud.AZURE);
        Step deleteTable = operations.deleteExternalPolarisTableFor(AfonCloud.AZURE);
        assertThat(createCatalog.isCallingPolaris()).isTrue();
        assertThat(deleteTable.isCallingPolaris()).isTrue();

        properties.setValue(AfonProperty.POLARIS_ACCESS, "https");
        createCatalog.getFunction().run();
        assertThat(calls).hasSize(1).first().asString().endsWith(" in azure at null");

        calls.clear();
        // the default
        properties.setValue(AfonProperty.POLARIS_ACCESS, "");
        createCatalog.getFunction().run();
        deleteTable.getFunction().run();
        assertThat(calls).hasSize(4);
        assertThat(calls.get(0)).isEqualTo("port-forward to app=polaris:8181 of azure");
        assertThat(calls.get(1)).startsWith("create catalog").endsWith(" in azure at localhost:54321");
        assertThat(calls.get(2)).isEqualTo("port-forward to app=polaris:8181 of azure");
        assertThat(calls.get(3)).startsWith("delete table").endsWith(" in azure at localhost:54321");
    }

    @Test
    void callingPolarisIsKeptByComposingStepsAndNotByOthers() throws Throwable {
        Step plain = new Step("plain", "plain", () -> { });
        Step calling = new Step("calling", "calling", () -> { }).callingPolaris();

        assertThat(plain.isCallingPolaris()).isFalse();
        assertThat(Step.sequence("both", "both", plain, calling).isCallingPolaris()).isTrue();
        assertThat(Step.sequence("none", "none", plain, plain).isCallingPolaris()).isFalse();
        assertThat(plain.andThen(calling).isCallingPolaris()).isTrue();
        assertThat(calling.withCleanup(plain).isCallingPolaris()).isTrue();
        assertThat(operations.configurePolarisUsersOnAllCatalogsFor(AfonCloud.AZURE).isCallingPolaris()).isTrue();
        assertThat(operations.checkPolarisAnswers(AfonCloud.AZURE).isCallingPolaris()).isFalse();
        assertThat(operations.configureOidcUsersFor(AfonCloud.AZURE).isCallingPolaris()).isFalse();
    }

    @Test
    void checkingKeyCloakAnswersSaysToSetUpTheKeyCloakStackOfTheCloudOrOfAnotherIfItHasNone() throws Throwable {
        properties.setValue(AfonProperty.OIDC_DOMAIN_NAME, "oauth.example");

        for (AfonCloud cloud : AfonCloud.values()) {
            operations.checkKeyCloakAnswers(cloud).getFunction().run();
        }

        assertThat(calls).hasSize(3).allSatisfy(call -> assertThat(call).startsWith(
            "check https://oauth.example/realms/master/.well-known/openid-configuration: Deploy the KeyCloak stack at OIDC_DOMAIN_NAME first"))
                         .satisfies(c -> assertThat(String.join("\n", c)).contains(
                             "manage-stack setup aws-keycloak", "manage-stack setup azure-keycloak", "manage-stack setup gcp-keycloak"));
    }

    @Test
    void doesNotValidateStackWithoutTfStateBeforeDeletingIt() {
        // a deployed stack would be synthesised, which needs the stack's config, so this passes only if it is not
        operations.validatePlanBeforeDeleting(StackId.parse("gcp-polaris"), cdktfDir.resolve("terraform.gcp-polaris.tfstate"));

        assertThat(calls).isEmpty();
    }

    @Test
    void doesNotValidateDeployedStackWithoutDefinitionBeforeDeletingIt() throws IOException {
        Path tfState = Files.createFile(cdktfDir.resolve("terraform.aws-nosuchstack.tfstate"));

        operations.validatePlanBeforeDeleting(StackId.parse("aws-nosuchstack"), tfState);

        assertThat(calls).isEmpty();
        assertThat(tfState).exists();
    }

    @Test
    void validatesDeployedStackAgainstTheConfigOfTheOperationsBeforeDeletingIt() throws IOException {
        Path tfState = Files.createFile(cdktfDir.resolve("terraform.aws-keycloak.tfstate"));

        operations.validatePlanBeforeDeleting(StackId.parse("aws-keycloak"), tfState);

        assertThat(calls).containsExactly("synthesise aws-keycloak with the config of the operations");
    }

    @Test
    void cannotDeleteDeployedStackThatFailsToValidate() throws IOException {
        Path tfState = Files.createFile(cdktfDir.resolve("terraform.aws-keycloak.tfstate"));
        synthesisFailure = new IllegalArgumentException("Property X not found");

        assertThatThrownBy(() -> operations.validatePlanBeforeDeleting(StackId.parse("aws-keycloak"), tfState))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Cannot delete stack aws-keycloak")
            .hasMessageContaining("Property X not found")
            .hasMessageContaining("afon-cli.sh validate-stack aws-keycloak")
            .hasCause(synthesisFailure);
    }

    @Test
    void deploysStackFromAPlanSynthesisedFromTheConfigOfTheOperations() throws Exception {
        operations.deployStack(StackId.parse("gcp-polaris")).getFunction().run();

        assertThat(calls).containsExactly("synthesise gcp-polaris with the config of the operations", "start gcp-polaris");
    }
}
