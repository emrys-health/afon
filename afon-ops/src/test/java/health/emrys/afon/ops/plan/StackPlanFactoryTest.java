package health.emrys.afon.ops.plan;

import health.emrys.afon.cdk.StackComponent;
import health.emrys.afon.cdk.StackDefinition;
import health.emrys.afon.cdk.StackDefinitions;
import health.emrys.afon.config.AfonCatalogs;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.steps.StackAction;
import health.emrys.afon.ops.steps.StackFilter;
import health.emrys.afon.ops.steps.Step;
import health.emrys.afon.ops.steps.StepOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.ParameterizedTest;
import health.emrys.afon.config.StackRole;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.AfonCloud;
import org.mockito.stubbing.Answer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static health.emrys.afon.config.AfonProperty.*;
import static health.emrys.afon.ops.steps.StackAction.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;

/**
 * Shows the steps derived from the components of each stack, for each action, and what else the components bring.
 */
class StackPlanFactoryTest {

    private final StackPlanFactory factory = new StackPlanFactory();

    private final AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");

    {
        properties.setValue(OIDC_DOMAIN_NAME, "oauth.example");
        properties.setValue(AWS_POLARIS_DOMAIN_NAME, "polaris.example");
        properties.setValue(AWS_JUPYTER_DOMAIN_NAME, "jupyter.example");
        properties.setValue(AZURE_POLARIS_DOMAIN_NAME, "polaris-azure.example");
        properties.setValue(AZURE_JUPYTER_DOMAIN_NAME, "jupyter-azure.example");
        properties.setValue(GCP_POLARIS_DOMAIN_NAME, "polaris-gcp.example");
        properties.setValue(AWS_EGRESS_IP, "");
        properties.setValue(AZURE_EGRESS_IP, "");
        properties.setValue(GCP_EGRESS_IP, "");
        properties.setValue(AWS_KEYCLOAK_EXTERNAL, "false");
        properties.setValue(AZURE_KEYCLOAK_EXTERNAL, "false");
    }

    /**
     * Creates each step named after the call that created it.
     */
    private final StepOperations ops = mock(StepOperations.class, (Answer<Object>) invocation -> {
        if (invocation.getMethod().getName().equals("properties")) {
            return properties;
        }
        if (invocation.getMethod().getName().equals("afonCatalogs")) {
            return new AfonCatalogs(properties);
        }
        if (invocation.getMethod().getName().equals("polarisViaPortForward")) {
            // as StepOperations decides it: through a port-forward to the pod, unless POLARIS_ACCESS is https
            return !"https".equalsIgnoreCase(properties.getValue(POLARIS_ACCESS, "port-forward"));
        }
        if (invocation.getMethod().getReturnType() != Step.class) {
            return RETURNS_DEFAULTS.answer(invocation);
        }
        String call = String.format("%s(%s)", invocation.getMethod().getName(),
            Arrays.stream(invocation.getArguments()).map(String::valueOf).collect(Collectors.joining(",")));
        return new Step(call, call, () -> {});
    });

    /**
     * The step waiting for the stack's Polaris and KeyCloak, then for the cluster to reach the domains the stack serves: not Jupyter's, if it has no Jupyter.
     */
    private static String waitForPolarisAndKeycloakIn(String cloud, boolean jupyter) {
        String suffix = cloud.equals("aws") ? "" : "-" + cloud;
        return "waitForPolarisAndKeycloakIn(" + cloud + ",[oauth.example, polaris" + suffix + ".example"
               + (jupyter ? ", jupyter" + suffix + ".example" : "") + "])";
    }

    /**
     * The steps, without the check of the databases, which every stack with one has, whether or not the config sets it, and which
     * the tests of it below show.
     */
    private List<String> derived(StackAction action, String stackId) {
        return derivedWithDatabaseCheck(action, stackId).stream()
            .filter(step -> !step.startsWith("checkDatabasesConfigured(") && !step.startsWith("checkCerts(")).toList();
    }

    private List<String> derivedWithDatabaseCheck(StackAction action, String stackId) {
        return factory.steps(action, StackId.parse(stackId), ops, false).stream().map(Step::getName).toList();
    }

    private static String deleteStack(String stackId) {
        return String.format("deleteStacksIn(%s,delete_%s_stack,stack %s and the legacy stack)", stackId, stackId.replace('-', '_'), stackId);
    }

    @Test
    void checksTheDatabasesTheComponentsUseBeforeDeletingOrDeploying() {
        properties.setValue(POLARIS_DB_HOST, "polaris-db.example");
        properties.setValue(KEYCLOAK_DB, "postgres");
        properties.setValue(KEYCLOAK_DB_URL, "jdbc:postgresql://kc-db.example:6543/keycloak?sslmode=require");
        properties.setValue(GUACAMOLE_DB_HOST, "");
        properties.setValue(GITEA_DB_HOST, "");

        // only the databases of the components of the stack: Polaris's, and not Keycloak's or Guacamole's
        assertThat(derivedWithDatabaseCheck(DELETE, "aws-polaris")).containsExactly(
            login("aws"),
            "checkDatabasesConfigured(aws-polaris,[Database[component=Polaris, property=POLARIS_DB_HOST, host=polaris-db.example]])",
            deleteStack("aws-polaris"), "deleteComplete(aws-polaris)");
        assertThat(derivedWithDatabaseCheck(DEPLOY, "aws-keycloak").get(1))
            .contains("Keycloak, property=KEYCLOAK_DB_URL, host=kc-db.example");
        // before the stacks it conflicts with are deleted, as are the certs
        assertThat(derivedWithDatabaseCheck(SETUP, "aws-polaris").subList(0, 4)).containsExactly(
            login("aws"), derivedWithDatabaseCheck(DELETE, "aws-polaris").get(1), "checkCerts(aws-polaris)", deleteConflicting("aws-polaris"));
        // every stack of the cloud is deleted, so the databases of all of them, once each
        assertThat(derivedWithDatabaseCheck(DELETE, "aws-all").get(1)).contains("polaris-db.example").contains("kc-db.example");
    }

    @Test
    void checksTheDatabasesTheConfigDoesNotSetSoThatTheyFailForWhoeverForgotThem() {
        properties.setValue(POLARIS_DB_HOST, " ");
        properties.setValue(KEYCLOAK_DB, "postgres");
        properties.setValue(KEYCLOAK_DB_URL, "jdbc:postgresql://:5432/keycloak"); // as it resolves from a POLARIS_DB_HOST that is not set
        properties.setValue(GUACAMOLE_DB_HOST, "");
        properties.setValue(GITEA_DB_HOST, "");

        for (StackAction action : StackAction.derivingSteps()) {
            assertThat(derivedWithDatabaseCheck(action, "aws-polaris")).anyMatch(
                step -> step.startsWith("checkDatabasesConfigured(aws-polaris,[Database[component=Polaris, property=POLARIS_DB_HOST, host= ]"));
        }
        assertThat(derivedWithDatabaseCheck(DEPLOY, "aws-keycloak").get(1))
            .contains("component=Keycloak, property=KEYCLOAK_DB_URL, host=]");
    }

    @Test
    void checksNoDatabaseOfAComponentThatKeepsItsDataInTheCluster() {
        properties.setValue(KEYCLOAK_DB, "");

        assertThat(derivedWithDatabaseCheck(DEPLOY, "aws-keycloak")).noneMatch(step -> step.startsWith("checkDatabasesConfigured("));
    }

    @Test
    void deploysEachStackAfterDeletingTheStacksConflictingWithIt() {
        assertThat(derived(DEPLOY, "aws-keycloak")).containsExactly(
            login("aws"), deleteConflicting("aws-keycloak"), "deployStack(aws-keycloak)", "waitForKeyCloak(aws)",
            "deployComplete(aws-keycloak)");
        // a stack with Polaris ends with Polaris restricted, but admits nobody to it, as there is no setup
        assertThat(derived(DEPLOY, "aws-polaris")).containsExactly(
            login("aws"), deleteConflicting("aws-polaris"), "checkKeyCloakAnswers(aws)", "deployStack(aws-polaris)",
            waitForPolarisAndKeycloakIn("aws", false), "deployComplete(aws-polaris)", "whitelistPolaris(aws,false)");
        assertThat(derived(DEPLOY, "aws-full")).containsExactly(
            login("aws"), deleteConflicting("aws-full"),
            "deployStack(aws-full)",
            waitForPolarisAndKeycloakIn("aws", true), "deployComplete(aws-full)", "whitelistPolaris(aws,false)");
        for (String cloud : List.of("azure", "gcp")) {
            String stack = cloud + "-polaris";
            assertThat(derived(DEPLOY, stack)).containsExactly(
                login(cloud), deleteConflicting(stack), "checkKeyCloakAnswers(" + cloud + ")", "deployStack(" + stack + ")",
                waitForPolarisAndKeycloakIn(cloud, false), "deployComplete(" + stack + ")", "whitelistPolaris(" + cloud + ",false)");
        }
    }

    @Test
    void deploysTheClusterThenGivesTheFederatedCredentialOfAnAzureAppWithoutASecret() {
        properties.setValue(AZURE_WORKLOAD_IDENTITY, "true");
        // the credential trusts the issuer of the cluster, which Polaris needs when it starts: so between the cluster and the rest
        assertThat(derived(DEPLOY, "azure-full")).containsExactly(
            login("azure"), deleteConflicting("azure-full"),
            "deployCluster(azure-full)", "ensureFederatedCredential(azure-full)", "deployStackAfterCluster(azure-full)",
            waitForPolarisAndKeycloakIn("azure", true), "deployComplete(azure-full)", "whitelistPolaris(azure,false)");
        assertThat(derived(SETUP, "azure-polaris")).contains(
            "deployCluster(azure-polaris)", "ensureFederatedCredential(azure-polaris)", "deployStackAfterCluster(azure-polaris)")
            .doesNotContain("deployStack(azure-polaris)");
        // nothing changes for a stack without Polaris, or in another cloud
        assertThat(derived(DEPLOY, "azure-keycloak")).containsExactly(
            login("azure"), deleteConflicting("azure-keycloak"), "deployStack(azure-keycloak)", "waitForKeyCloak(azure)",
            "deployComplete(azure-keycloak)");
        assertThat(derived(DEPLOY, "aws-full")).contains("deployStack(aws-full)").doesNotContain("deployCluster(aws-full)");
    }

    @Test
    void deploysAnAzureStackInOneStepWithTheSecretOfTheApp() {
        properties.setValue(AZURE_WORKLOAD_IDENTITY, "false");
        assertThat(derived(DEPLOY, "azure-full")).contains("deployStack(azure-full)")
            .doesNotContain("deployCluster(azure-full)", "ensureFederatedCredential(azure-full)");
    }

    @Test
    void setsUpEachStackAfterDeployingItInOrderOfTheComponents() {
        assertThat(derived(SETUP, "aws-keycloak")).containsExactly(
            login("aws"), deleteConflicting("aws-keycloak"), "deployStack(aws-keycloak)", "waitForKeyCloak(aws)",
            "deployComplete(aws-keycloak)", "configureOidcUsersFor(aws)", "setupComplete(aws-keycloak)");
        // Polaris is reached through a port-forward to its pod by default, so nobody is admitted to it, and it ends restricted
        assertThat(derived(SETUP, "aws-polaris")).containsExactly(
            login("aws"), deleteConflicting("aws-polaris"), "checkKeyCloakAnswers(aws)", "deployStack(aws-polaris)",
            waitForPolarisAndKeycloakIn("aws", false), "deployComplete(aws-polaris)", "waitForPolarisToAnswer(aws)",
            "configureOidcUsersFor(aws)", "createAllCatalogsFor(aws)", "configurePolarisUsersOnAllCatalogsFor(aws)", "setupComplete(aws-polaris)",
            "whitelistPolaris(aws,false)");
        assertThat(derived(SETUP, "aws-full")).containsExactly(
            login("aws"), deleteConflicting("aws-full"),
            "deployStack(aws-full)",
            waitForPolarisAndKeycloakIn("aws", true), "deployComplete(aws-full)", "waitForPolarisToAnswer(aws)",
            "configureOidcUsersFor(aws)",
            "createAllCatalogsFor(aws)", "configurePolarisUsersOnAllCatalogsFor(aws)", "configureJupyterClientFor(aws)",
            "setupComplete(aws-full)", "whitelistPolaris(aws,false)");
        for (String cloud : List.of("azure", "gcp")) {
            String stack = cloud + "-polaris";
            assertThat(derived(SETUP, stack)).containsExactly(
                login(cloud), deleteConflicting(stack), "checkKeyCloakAnswers(" + cloud + ")", "deployStack(" + stack + ")",
                waitForPolarisAndKeycloakIn(cloud, false), "deployComplete(" + stack + ")", "waitForPolarisToAnswer(" + cloud + ")",
                "configureOidcUsersFor(" + cloud + ")",
                "createAllCatalogsFor(" + cloud + ")", "configurePolarisUsersOnAllCatalogsFor(" + cloud + ")", "setupComplete(" + stack + ")",
                "whitelistPolaris(" + cloud + ",false)");
        }
    }

    @Test
    void admitsTheCallerToPolarisBeforeTheSetupStepsIfItIsReachedThroughItsDomainName() {
        properties.setValue(POLARIS_ACCESS, "https");
        // after the deploy, before the first step calling Polaris, and again restricted at the end
        assertThat(derived(SETUP, "aws-polaris")).containsExactly(
            login("aws"), deleteConflicting("aws-polaris"), "checkKeyCloakAnswers(aws)", "deployStack(aws-polaris)",
            waitForPolarisAndKeycloakIn("aws", false), "deployComplete(aws-polaris)", "whitelistPolaris(aws,true)",
            "waitForPolarisToAnswer(aws)", "configureOidcUsersFor(aws)", "createAllCatalogsFor(aws)", "configurePolarisUsersOnAllCatalogsFor(aws)",
            "setupComplete(aws-polaris)", "whitelistPolaris(aws,false)");
        // the caller is taken off again even if a step fails in between, as if by a finally
        Step admit = factory.steps(SETUP, StackId.parse("aws-polaris"), ops, false).stream()
                            .filter(step -> step.getName().equals("whitelistPolaris(aws,true)")).findFirst().orElseThrow();
        assertThat(admit.getCleanup().getName()).isEqualTo("whitelistPolaris(aws,false)");
        // no setup, no caller to admit
        assertThat(derived(DEPLOY, "aws-polaris")).doesNotContain("whitelistPolaris(aws,true)").endsWith("whitelistPolaris(aws,false)");
        // a stack without Polaris has no ingress to restrict
        assertThat(derived(SETUP, "aws-keycloak")).noneMatch(step -> step.startsWith("whitelistPolaris("));
    }

    @Test
    void aScenarioCallingPolarisFromThisMachineAdmitsItIfPolarisIsReachedThroughItsDomainName() {
        List<Step> scenario = List.of(new Step("calls", "calls", () -> {}).callingPolaris(), new Step("other", "other", () -> {}));
        List<Step> unrelated = List.of(new Step("other", "other", () -> {}));
        StackId stack = StackId.parse("aws-full");
        // by default through a port-forward to the pod: nothing to admit
        assertThat(names(factory.admittingCaller(stack, scenario, ops))).containsExactly("calls", "other");

        properties.setValue(POLARIS_ACCESS, "https");
        List<Step> admitting = factory.admittingCaller(stack, scenario, ops);
        assertThat(names(admitting)).containsExactly("whitelistPolaris(aws,true)", "calls", "other", "whitelistPolaris(aws,false)");
        // restricted again even if a step fails
        assertThat(admitting.get(0).getCleanup().getName()).isEqualTo("whitelistPolaris(aws,false)");
        // nothing calls Polaris from the machine, or the stack has no Polaris
        assertThat(names(factory.admittingCaller(stack, unrelated, ops))).containsExactly("other");
        assertThat(names(factory.admittingCaller(StackId.parse("aws-keycloak"), scenario, ops))).containsExactly("calls", "other");
    }

    private static List<String> names(List<Step> steps) {
        return steps.stream().map(Step::getName).toList();
    }

    @Test
    void deletesJustTheStackAndTheLegacyStackOrEveryStackOfTheCloud() {
        for (String stack : List.of("aws-keycloak", "aws-polaris", "aws-full", "azure-keycloak", "azure-polaris", "gcp-keycloak", "gcp-polaris", "gcp-full")) {
            assertThat(derived(DELETE, stack)).as(stack).containsExactly(login(stack.split("-")[0]), deleteStack(stack), "deleteComplete(" + stack + ")");
        }
        for (String cloud : List.of("aws", "azure", "gcp")) {
            assertThat(derived(DELETE, cloud + "-all")).containsExactly(login(cloud), "deleteStackIn(" + cloud + ")", "deleteComplete(" + cloud + "-all)");
        }
    }

    @Test
    void stacksConflictWhenHoldingCommonExclusiveResource() {
        StackId keycloak = StackId.parse("aws-keycloak");
        StackId polaris = StackId.parse("aws-polaris");
        StackId full = StackId.parse("aws-full");
        // KeyCloak and Polaris run side by side, as Polaris uses KeyCloak rather than deploying its own
        assertThat(factory.conflicts(polaris, "aws-keycloak", properties)).isFalse();
        assertThat(factory.conflicts(keycloak, "aws-polaris", properties)).isFalse();
        // the full stack deploys its own KeyCloak and Polaris
        assertThat(factory.conflicts(full, "aws-keycloak", properties)).isTrue();
        assertThat(factory.conflicts(full, "aws-polaris", properties)).isTrue();
        assertThat(factory.conflicts(keycloak, "aws-full", properties)).isTrue();
        assertThat(factory.conflicts(polaris, "aws-full", properties)).isTrue();
        // stacks of different clouds hold nothing in common
        assertThat(factory.conflicts(StackId.parse("azure-polaris"), "aws-full", properties)).isFalse();
        assertThat(factory.conflicts(StackId.parse("gcp-polaris"), "azure-polaris", properties)).isFalse();
        // as on the other clouds, the KeyCloak and Polaris stacks of GCP run side by side
        assertThat(factory.conflicts(StackId.parse("gcp-polaris"), "gcp-keycloak", properties)).isFalse();
        assertThat(factory.conflicts(StackId.parse("gcp-keycloak"), "gcp-polaris", properties)).isFalse();
        // a stack conflicts with itself, the legacy stack of its cloud, and any stack that is not defined, as its resources are unknown
        for (StackId stackId : List.of(keycloak, polaris, full, StackId.parse("azure-polaris"), StackId.parse("gcp-keycloak"), StackId.parse("gcp-polaris"))) {
            assertThat(factory.conflicts(stackId, stackId.toString(), properties)).as(stackId.toString()).isTrue();
            assertThat(factory.conflicts(stackId, stackId.cloud().toString(), properties)).as(stackId.toString()).isTrue();
            assertThat(factory.conflicts(stackId, stackId.cloud() + "-unknown", properties)).as(stackId.toString()).isTrue();
        }
    }

    @Test
    void fullStackRunsSideBySideWithKeyCloakStackWhenUsingExternalKeyCloak() {
        properties.setValue(AWS_KEYCLOAK_EXTERNAL, "true");
        properties.setValue(AWS_EGRESS_IP, "");
        assertThat(factory.conflicts(StackId.parse("aws-full"), "aws-keycloak", properties)).isFalse();
        assertThat(factory.conflicts(StackId.parse("aws-keycloak"), "aws-full", properties)).isFalse();
        // still holding the Polaris domain name
        assertThat(factory.conflicts(StackId.parse("aws-full"), "aws-polaris", properties)).isTrue();
    }

    @Test
    void keyCloakStackPinningItsOwnEgressIpStillRunsSideBySideWithPolarisStack() {
        properties.setValue(AWS_EGRESS_IP, "192.0.2.1");
        properties.setValue(AWS_KEYCLOAK_EGRESS_IP, "192.0.2.2");
        assertThat(factory.heldResources(StackId.parse("aws-keycloak"), properties)).contains(AWS_KEYCLOAK_EGRESS_IP).doesNotContain(AWS_EGRESS_IP);
        assertThat(factory.conflicts(StackId.parse("aws-polaris"), "aws-keycloak", properties)).isFalse();
    }

    @Test
    void deletingAStackNeverRefusesToDeleteTheLegacyStackOrItself() {
        List<StackFilter> filters = new ArrayList<>();
        factory.steps(DELETE, StackId.parse("aws-keycloak"), recordingFiltersIn(filters), false);

        StackFilter filter = filters.get(0);
        assertThat(filter.selects()).accepts("aws-keycloak", "aws").rejects("aws-full", "azure-polaris");
        assertThat(filter.refusal().apply("aws-keycloak")).isNull();
        assertThat(filter.refusal().apply("aws")).isNull();
    }

    private StepOperations recordingFiltersIn(List<StackFilter> filters) {
        return mock(StepOperations.class, (Answer<Object>) invocation -> {
            if (invocation.getMethod().getName().equals("properties")) {
                return properties;
            }
            Arrays.stream(invocation.getArguments()).filter(StackFilter.class::isInstance)
                  .forEach(arg -> filters.add((StackFilter) arg));
            return invocation.getMethod().getReturnType() == Step.class
                   ? new Step("step", "step", () -> {}) : RETURNS_DEFAULTS.answer(invocation);
        });
    }

    @Test
    void stacksComposedOfComponentsAreManagedLikeTheOthers() {
        assertThat(derived(DEPLOY, "azure-full")).containsExactly(
            login("azure"), deleteConflicting("azure-full"), "deployStack(azure-full)",
            waitForPolarisAndKeycloakIn("azure", true), "deployComplete(azure-full)", "whitelistPolaris(azure,false)");
        assertThat(derived(SETUP, "azure-full")).containsExactly(
            login("azure"), deleteConflicting("azure-full"), "deployStack(azure-full)",
            waitForPolarisAndKeycloakIn("azure", true), "deployComplete(azure-full)", "waitForPolarisToAnswer(azure)",
            "configureOidcUsersFor(azure)",
            "createAllCatalogsFor(azure)", "configurePolarisUsersOnAllCatalogsFor(azure)", "configureJupyterClientFor(azure)",
            "setupComplete(azure-full)", "whitelistPolaris(azure,false)");
    }

    @Test
    void stackAddedInYamlIsManagedAndConflictsLikeTheBundledOnes() {
        properties.setValue(AWS_KEYCLOAK_EXTERNAL, "false");
        assertThat(derived(SETUP, "aws-lab")).first().isEqualTo(login("aws"));
        assertThat(derived(SETUP, "aws-lab")).element(1).isEqualTo(deleteConflicting("aws-lab"));
        assertThat(derived(SETUP, "aws-lab")).contains("deployComplete(aws-lab)", "setupComplete(aws-lab)")
                                              .last().isEqualTo("whitelistPolaris(aws,false)");
        // it deploys its own Polaris and KeyCloak, so holds what the other stacks hold
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "aws-polaris", properties)).isTrue();
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "aws-keycloak", properties)).isTrue();
        assertThat(factory.conflicts(StackId.parse("aws-polaris"), "aws-lab", properties)).isTrue();
        // the KeyCloak is at OIDC_DOMAIN_NAME whatever the cloud, so it conflicts with the other clouds' stacks that deploy their own
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "azure-full", properties)).isTrue();
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "gcp-polaris", properties)).isFalse();
        // with a KeyCloak domain of its own, the AWS stack no longer conflicts with the Azure one
        properties.setValue(AWS_OIDC_DOMAIN_NAME, "oauth-aws.example");
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "azure-full", properties)).isFalse();
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "aws-keycloak", properties)).isTrue();
        properties.setValue(AWS_OIDC_DOMAIN_NAME, "");
        // with the KeyCloak of another stack, it no longer holds its domain
        properties.setValue(AWS_KEYCLOAK_EXTERNAL, "true");
        assertThat(factory.conflicts(StackId.parse("aws-lab"), "aws-keycloak", properties)).isFalse();
        assertThat(derived(DEPLOY, "aws-lab")).contains("checkKeyCloakAnswers(aws)");
    }

    @Test
    void snowflakeStackIsSetUpAsTheFullStackSinceSnowflakeDeploysAndConfiguresNothing() {
        List<String> full = derived(SETUP, "aws-full");
        List<String> snowflake = derived(SETUP, "aws-snowflake");
        assertThat(snowflake).hasSameSizeAs(full);
        assertThat(snowflake).containsExactlyElementsOf(full.stream().map(step -> step.replace("aws-full", "aws-snowflake").replace("aws_full", "aws_snowflake")).toList());
        // it holds what the full stack holds, so they conflict
        assertThat(factory.conflicts(StackId.parse("aws-snowflake"), "aws-full", properties)).isTrue();
    }

    @Test
    void stacksRunTheScenariosOfTheirComponentsInOrderOfListing() {
        // the scenarios of the components, in the order of the components: Spark's, then Snowflake's
        assertThat(factory.scenarios(StackId.parse("aws-snowflake"), properties).keySet())
            .containsExactly("external-azure", "reading-aws", "reading-azure", "reading-gcp", "writing-azure");
        assertThat(factory.scenarios(StackId.parse("aws-full"), properties).keySet()).containsExactly("external-azure");
        // no Spark, so nothing to defer to the Azure Polaris
        assertThat(factory.scenarios(StackId.parse("aws-polaris"), properties)).isEmpty();
        assertThat(factory.scenarios(StackId.parse("aws-keycloak"), properties)).isEmpty();
        assertThat(factory.scenarios(StackId.parse("aws-all"), properties)).isEmpty();
        assertThat(factory.scenarios(StackId.parse("azure-full"), properties)).isEmpty();
    }

    @Test
    void externalAzureChecksTheAzurePolarisBeforeFederatingToIt() {
        properties.setValue(AZURE_POLARIS_DOMAIN_NAME, "polaris-azure.example");
        assertThat(factory.scenarioSteps(StackId.parse("aws-full"), "external-azure", ops).stream().map(Step::getName).toList())
            .hasSize(4)
            .satisfiesExactly(
                step -> assertThat(step).isEqualTo("checkPolarisAnswers(azure)"),
                step -> assertThat(step).startsWith("deleteExternalPolarisTableFor(azure)"),
                step -> assertThat(step).startsWith("createExternalCatalogFor(azure)"),
                step -> assertThat(step).startsWith("runAwsSparkDeferringToAzurePolarisHostingExternalCatalog"));
    }

    @Test
    void scenarioStepsAreOnlyCreatedWhenRun() {
        assertThat(factory.scenarioSteps(StackId.parse("aws-snowflake"), "reading-azure", ops).stream().map(Step::getName).toList())
            .hasSize(2).first().asString().startsWith("runSparkWritingTo(aws,azure)");
        assertThat(factory.scenarioSteps(StackId.parse("aws-snowflake"), "reading-aws", ops)).hasSize(1);
        assertThat(factory.scenarioSteps(StackId.parse("aws-snowflake"), "writing-azure", ops).stream().map(Step::getName).toList())
            .hasSize(4).first().asString().startsWith("snowflakeWritingTo(azure)");
        assertThatThrownBy(() -> factory.scenarioSteps(StackId.parse("aws-full"), "reading-aws", ops))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Stack 'aws-full' has no scenario 'reading-aws'");
    }

    @Test
    void providesTheStepsOfEveryActionOnEveryStackDefinedAndOnlyDeletesEveryStackOfACloud() {
        assertThat(factory.supportedActions().keySet().stream().map(StackId::toString)).containsExactly(
            "aws-all", "aws-full", "aws-keycloak", "aws-lab", "aws-polaris", "aws-snowflake",
            "azure-all", "azure-full", "azure-keycloak", "azure-polaris", "gcp-all", "gcp-full", "gcp-keycloak", "gcp-polaris");
        factory.supportedActions().forEach((stackId, actions) -> assertThat(actions).as(stackId.toString())
            .isEqualTo(stackId.isAll() ? List.of(DELETE) : List.of(DELETE, DEPLOY, SETUP)));

        assertThat(factory.stepsProviderFor(DEPLOY, StackId.parse("aws-all"), false)).isNull();
        assertThat(factory.stepsProviderFor(DEPLOY, StackId.parse("aws-unknown"), false)).isNull();
        assertThat(factory.stepsProviderFor(SETUP, StackId.parse("azure-full"), false)).isNotNull();
        assertThatThrownBy(() -> factory.steps(SETUP, StackId.parse("aws-all"), ops, false))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Unsupported action 'setup' on stack 'aws-all'");
    }

    @Test
    void aStackWithItsOwnKeyCloakDoesNotCheckAnotherOne() {
        properties.setValue(AWS_KEYCLOAK_EXTERNAL, "false");
        assertThat(derived(DEPLOY, "aws-full")).noneMatch(step -> step.startsWith("checkKeyCloakAnswers("));

        properties.setValue(AWS_KEYCLOAK_EXTERNAL, "true");
        assertThat(derived(DEPLOY, "aws-full")).contains("checkKeyCloakAnswers(aws)");
        // the stack no longer holds the KeyCloak domain, so no longer conflicts with the stack that does
        properties.setValue(AWS_EGRESS_IP, "");
        assertThat(factory.conflicts(StackId.parse("aws-full"), "aws-keycloak", properties)).isFalse();
    }

    @Test
    void azureStacksFollowTheSameRulesAsAwsOnesWithTheirOwnKeyCloakSwitch() {
        // azure-keycloak is only the KeyCloak, which azure-polaris uses
        assertThat(derived(DEPLOY, "azure-keycloak")).containsExactly(
            login("azure"), deleteConflicting("azure-keycloak"), "deployStack(azure-keycloak)", "waitForKeyCloak(azure)",
            "deployComplete(azure-keycloak)");
        assertThat(derived(SETUP, "azure-keycloak")).containsExactly(
            login("azure"), deleteConflicting("azure-keycloak"), "deployStack(azure-keycloak)", "waitForKeyCloak(azure)",
            "deployComplete(azure-keycloak)", "configureOidcUsersFor(azure)", "setupComplete(azure-keycloak)");
        // azure-full deploys its own KeyCloak, so conflicts with the stack that does, unless configured to use it
        assertThat(derived(DEPLOY, "azure-full")).noneMatch(step -> step.startsWith("checkKeyCloakAnswers("));
        assertThat(factory.conflicts(StackId.parse("azure-full"), "azure-keycloak", properties)).isTrue();
        assertThat(factory.conflicts(StackId.parse("azure-polaris"), "azure-keycloak", properties)).isFalse();
        properties.setValue(AZURE_KEYCLOAK_EXTERNAL, "true");
        assertThat(derived(DEPLOY, "azure-full")).contains("checkKeyCloakAnswers(azure)");
        assertThat(factory.conflicts(StackId.parse("azure-full"), "azure-keycloak", properties)).isFalse();
        assertThat(factory.conflicts(StackId.parse("azure-keycloak"), "azure-full", properties)).isFalse();
        // still holding the Polaris domain name
        assertThat(factory.conflicts(StackId.parse("azure-full"), "azure-polaris", properties)).isTrue();
        // the switch of one cloud does not affect the stacks of another
        assertThat(derived(DEPLOY, "aws-full")).noneMatch(step -> step.startsWith("checkKeyCloakAnswers("));
    }

    @Test
    void everyComponentOfEveryStackDeclaresWhatItBringsToTheActions() {
        ComponentPlanRegistry registry = ComponentPlanRegistry.standard();
        for (StackDefinition definition : StackDefinitions.all()) {
            for (StackComponent component : definition.componentsFor(properties)) {
                assertThat(registry.of(component)).as("%s of %s", component.getClass().getSimpleName(), definition.id()).isNotNull();
            }
        }
        assertThatThrownBy(() -> new ComponentPlanRegistry().of(new health.emrys.afon.cdk.components.PolarisComponent()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("No manage-stack plan declared for PolarisComponent");
    }

    @Test
    void refusesToDeleteAnotherConflictingStackUnlessReplacing() {
        List<StackFilter> filters = new ArrayList<>();
        StepOperations recording = recordingFiltersIn(filters);
        properties.setValue(AWS_EGRESS_IP, "");

        factory.steps(DEPLOY, StackId.parse("aws-polaris"), recording, false);
        factory.steps(DEPLOY, StackId.parse("aws-polaris"), recording, true);

        StackFilter keeping = filters.get(0);
        StackFilter replacing = filters.get(1);
        assertThat(keeping.refusal().apply("aws-full").reason())
            .isEqualTo("stack aws-full is running and already deploys Polaris at polaris.example (AWS_POLARIS_DOMAIN_NAME)");
        assertThat(keeping.refusal().apply("aws-polaris")).isNull();
        assertThat(replacing.refusal().apply("aws-full")).isNull();

        // it names every resource held in common, and how to delete the stack instead
        properties.setValue(AWS_EGRESS_IP, "203.0.113.7");
        filters.clear();
        factory.steps(DEPLOY, StackId.parse("aws-polaris"), recording, false);
        assertThat(filters.get(0).refusal().apply("aws-full")).isEqualTo(new StackFilter.Refusal(
            "stack aws-full is running and already deploys Polaris at polaris.example (AWS_POLARIS_DOMAIN_NAME), "
            + "and holds the pinned egress IP 203.0.113.7 (AWS_EGRESS_IP)",
            "afon-cli.sh manage-stack delete aws-full"));
        assertThat(filters.get(0).refusal().apply("aws-keycloak")).isNull();
        assertThat(filters.get(0).refusal().apply("aws").reason()).startsWith("the legacy stack aws");
    }

    @Test
    void azureStacksPinningTheEgressIpConflictOnIt() {
        List<StackFilter> filters = new ArrayList<>();
        StepOperations recording = recordingFiltersIn(filters);
        properties.setValue(AZURE_EGRESS_IP, "51.142.64.202");

        factory.steps(DEPLOY, StackId.parse("azure-polaris"), recording, false);

        // azure-full holds the same address as azure-polaris, besides what they deploy in common
        assertThat(filters.get(0).refusal().apply("azure-full").reason())
            .contains("and holds the pinned egress IP 51.142.64.202 (AZURE_EGRESS_IP)");
        // a stack that does not pin it, or another cloud's, does not hold it
        assertThat(filters.get(0).refusal().apply("azure-keycloak")).isNull();
        assertThat(filters.get(0).refusal().apply("aws-full")).isNull();

        // and an address that is not configured is not held
        properties.setValue(AZURE_EGRESS_IP, "");
        filters.clear();
        factory.steps(DEPLOY, StackId.parse("azure-polaris"), recording, false);
        assertThat(filters.get(0).refusal().apply("azure-full").reason()).doesNotContain("egress IP");
    }

    @ParameterizedTest
    @EnumSource(AfonCloud.class)
    void theIdentityStackOfAProjectHoldsTheEgressIpOfTheProject(AfonCloud cloud) {
        AfonProperty egressIp = AfonCloudProperty.EGRESS_IP.forCloud(cloud).orElseThrow();
        StackId identity = StackDefinitions.withRole(cloud, StackRole.IDENTITY).orElseThrow().id();
        properties.setValue(egressIp, "203.0.113.7");

        // outside a project it never holds it, as the stacks that serve users do
        assertThat(factory.heldResources(identity, properties)).doesNotContain(egressIp);

        // in a project it does, as the project is an env of its own
        properties.setValue(AfonProperty.PROJECT_ID, "a-project");
        assertThat(factory.heldResources(identity, properties)).contains(egressIp);

        // but an address that the project does not name is not held
        properties.setValue(egressIp, "");
        assertThat(factory.heldResources(identity, properties)).doesNotContain(egressIp);
    }

    @Test
    void theGcpStackHoldsTheEgressIpItPins() {
        properties.setValue(GCP_EGRESS_IP, "35.197.200.10");

        // gcp-polaris holds the address like the stacks of the other clouds, but gcp-keycloak never does
        assertThat(factory.heldResources(StackId.parse("gcp-polaris"), properties)).contains(GCP_EGRESS_IP);
        assertThat(factory.heldResources(StackId.parse("gcp-keycloak"), properties)).doesNotContain(GCP_EGRESS_IP);
        assertThat(factory.heldResources(StackId.parse("azure-polaris"), properties)).doesNotContain(GCP_EGRESS_IP);

        // and an address that is not configured is not held
        properties.setValue(GCP_EGRESS_IP, "");
        assertThat(factory.heldResources(StackId.parse("gcp-polaris"), properties)).doesNotContain(GCP_EGRESS_IP);
    }

    private static String login(String cloud) {
        return "checkLogin(" + cloud + ")";
    }

    private static String deleteConflicting(String stackId) {
        return String.format("deleteStacksIn(%s,delete_stacks_conflicting_with_%s,stacks conflicting with %s)",
                             stackId, stackId.replace('-', '_'), stackId);
    }
}
