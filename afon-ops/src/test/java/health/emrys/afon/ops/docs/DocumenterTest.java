package health.emrys.afon.ops.docs;

import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.config.FileUserProvider;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.StackId;
import health.emrys.afon.ops.steps.StackAction;
import health.emrys.afon.ops.steps.Step;
import health.emrys.afon.ops.steps.StepOperations;
import org.junit.jupiter.api.Test;

import java.util.List;

import static health.emrys.afon.config.AfonProperty.POLARIS_SECRET;
import static org.assertj.core.api.Assertions.assertThat;

class DocumenterTest {

    /** Not the config of whoever runs the tests, which may keep its secrets in the secret store */
    @BeforeAll
    static void useAnEmptyHome(@TempDir Path home) {
        System.setProperty(ConfigUtils.AFON_HOME_PROPERTY, home.toString());
    }

    @AfterAll
    static void forgetTheEmptyHome() {
        System.clearProperty(ConfigUtils.AFON_HOME_PROPERTY);
    }

    private final AfonPropertyProvider properties =
        new FilePropertyProvider("src/test/resources/config", List.of("test", "secret"));
    private final Documenter documenter = new Documenter(properties, new FileUserProvider());

    @Test
    void canRedactSecrets() {
        String secret = properties.getValue(POLARIS_SECRET);
        DocumentMetadata document = new DocumentMetadata() {
            public String getDescription() {
                return "Log in with secret " + secret;
            }

            public String getFilename() {
                return "secret.md";
            }

            public String getFurtherNotes() {
                return "";
            }

            public List<Step> steps(StepOperations stepOperations) {
                return List.of();
            }
        };
        assertThat(documenter.getContent(document))
            .contains("Log in with secret <polaris_secret>")
            .doesNotContain(secret);
    }

    @Test
    void doesNotDocumentSecrets() {
        String content = documenter.getContent(new StackDocument(properties, new FileUserProvider(), StackAction.DEPLOY, StackId.parse("aws-full")));
        assertThat(content).contains("manage-stack deploy aws-full");
        assertThat(content).doesNotContain(properties.getValue(POLARIS_SECRET));
    }

    @Test
    void documentsSnowflakeScenariosAsRunByManageStack() {
        // the scenarios read the catalogs, which the template config defines
        AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");
        Documenter documenter = new Documenter(properties, new FileUserProvider());
        String content = documenter.getContent(new ScenarioDocument(properties, new FileUserProvider(), StackId.parse("aws-snowflake"), "reading-azure"));
        assertThat(content)
            .contains("manage-stack setup aws-snowflake")
            .contains("manage-stack run aws-snowflake reading-azure")
            .contains("manage-stack run aws-snowflake reading-azure ")
            .contains("snowflake_reads_catalog_azure")
            .doesNotContain("deploy-snowflake");
        // the scenario spanning two stacks says to set up both
        assertThat(documenter.getContent(new ScenarioDocument(properties, new FileUserProvider(), StackId.parse("aws-full"), "external-azure")))
            .contains("manage-stack setup aws-full", "manage-stack setup azure-polaris")
            .contains("manage-stack run aws-full external-azure")
            .contains("- check_polaris_answers_for_cloud_azure")
            .contains("- create_catalog_azure_external_for_cloud_azure")
            .contains("answers with one of 200, 401, 403");
        assertThat(documenter.getContent(new ScenarioDocument(properties, new FileUserProvider(), StackId.parse("aws-snowflake"), "writing-azure")))
            .contains("manage-stack run aws-snowflake writing-azure")
            .contains("snowflake_writes_to_azure");
    }

    @Test
    void documentsEveryDocumentWithTheStepsManageStackRuns() {
        AfonPropertyProvider templates = new FilePropertyProvider("../templates/config");
        List<DocumentMetadata> documents = new DocumentFinder(templates, new FileUserProvider()).findDocuments();
        assertThat(documents).isNotEmpty();
        for (DocumentMetadata document : documents) {
            assertThat(new Documenter(templates, new FileUserProvider()).getContent(document))
                .as(document.getClass().getSimpleName()).contains("The steps being run are:");
        }
        // the steps are those derived from the components of the stack, which report the deployment complete
        assertThat(new Documenter(templates, new FileUserProvider()).getContent(new StackDocument(templates, new FileUserProvider(), StackAction.SETUP, StackId.parse("aws-keycloak"))))
            .contains("- deploy_complete_for_aws_keycloak", "- setup_complete_for_aws_keycloak");
    }

    @Test
    void documentsAFlowWithItsStepsGroupedByItem() {
        AfonPropertyProvider properties = new FilePropertyProvider("../templates/config");
        String content = new Documenter(properties, new FileUserProvider()).getContent(new FlowDocument(properties, new FileUserProvider(), "cross-cloud-azure"));
        assertThat(content)
            .contains("manage-stack run cross-cloud-azure")
            .contains("1. `setup aws-full`", "2. `setup azure-polaris`", "3. `run aws-full external-azure`")
            .contains("    - 2:deploy_complete_for_azure_polaris")
            .contains("## 1. setup aws-full", "## 2. setup azure-polaris", "## 3. run aws-full external-azure")
            .contains("manage-stack run cross-cloud-azure 3:");
        assertThat(content.indexOf("## 1. setup aws-full")).isLessThan(content.indexOf("## 2. setup azure-polaris"));
    }

    @Test
    void everyFlowHasADocument() {
        List<DocumentMetadata> documents = new DocumentFinder(new FilePropertyProvider("../templates/config"), new FileUserProvider()).findDocuments();
        assertThat(documents.stream().filter(FlowDocument.class::isInstance)
                            .map(document -> ((FlowDocument) document).flowName()))
            .containsExactlyInAnyOrderElementsOf(
                health.emrys.afon.ops.flow.StackFlows.all().stream().map(health.emrys.afon.ops.flow.StackFlow::name).toList());
    }

}
