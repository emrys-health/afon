package health.emrys.afon.cdk.components;

import com.hashicorp.cdktf.providers.helm.release.ReleaseSet;
import health.emrys.afon.cdk.DockerImageDefinitions;
import health.emrys.afon.cdk.DockerImageResolver;
import health.emrys.afon.cdk.DockerImages;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class KyvernoComponentTest {

    private static final String KEY = "-----BEGIN PUBLIC KEY-----\nabc\n-----END PUBLIC KEY-----";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> spec(KyvernoComponent.Mode mode) {
        return (Map<String, Object>) KyvernoComponent.imagePolicy(KEY, mode).get("spec");
    }

    @SuppressWarnings("unchecked")
    @Test
    void auditPolicyRecordsTheUnsignedImagesOfTheNamespacesLabelledAudit() {
        Map<String, Object> policy = KyvernoComponent.imagePolicy(KEY, KyvernoComponent.Mode.AUDIT);
        Map<String, Object> spec = spec(KyvernoComponent.Mode.AUDIT);

        assertThat(policy).containsEntry("kind", "ImageValidatingPolicy").containsEntry("apiVersion", "policies.kyverno.io/v1");
        assertThat(((Map<String, Object>) policy.get("metadata")).get("name")).isEqualTo("emrys-verify-images-audit");
        assertThat(spec.get("validationActions")).isEqualTo(List.of("Audit"));
        assertThat(spec.get("failurePolicy")).isEqualTo("Ignore");
        assertThat(((Map<String, Object>) spec.get("matchConstraints")).get("namespaceSelector"))
            .isEqualTo(Map.of("matchLabels", Map.of(KyvernoComponent.NAMESPACE_LABEL, "audit")));
    }

    @SuppressWarnings("unchecked")
    @Test
    void enforcePolicyRejectsThemAndFailsClosedOnTheNamespacesLabelledEnforce() {
        Map<String, Object> spec = spec(KyvernoComponent.Mode.ENFORCE);

        assertThat(spec.get("validationActions")).isEqualTo(List.of("Deny"));
        assertThat(spec.get("failurePolicy")).isEqualTo("Fail");
        assertThat(((Map<String, Object>) spec.get("matchConstraints")).get("namespaceSelector"))
            .isEqualTo(Map.of("matchLabels", Map.of(KyvernoComponent.NAMESPACE_LABEL, "enforce")));
    }

    @SuppressWarnings("unchecked")
    @Test
    void bothCheckTheContainersAndInitContainersAgainstTheKey() {
        for (KyvernoComponent.Mode mode : KyvernoComponent.Mode.values()) {
            Map<String, Object> spec = spec(mode);
            var attestor = ((List<Map<String, Object>>) spec.get("attestors")).get(0);
            var cosign = (Map<String, Object>) attestor.get("cosign");
            assertThat(cosign.get("key")).isEqualTo(Map.of("data", KEY));
            assertThat(cosign.get("ctlog")).isEqualTo(Map.of("insecureIgnoreTlog", true, "insecureIgnoreSCT", true));
            assertThat(((List<Map<String, Object>>) spec.get("validations")).get(0).get("expression").toString())
                .contains("images.containers + images.initContainers").contains("verifyImageSignatures(image, [attestors.emrys])");
        }
    }

    @Test
    void imagesComeFromTheRegistryOfTheChartUnlessOneIsSet() {
        assertThat(KyvernoComponent.imageRegistryValues("")).isEmpty();
        assertThat(KyvernoComponent.imageRegistryValues("  ")).isEmpty();
        assertThat(KyvernoComponent.imageRegistryValues(null)).isEmpty();

        var values = KyvernoComponent.imageRegistryValues(" ghcr.io ");
        assertThat(values).hasSize(1);
        assertThat(values.get(0).getName()).isEqualTo("global.image.registry");
        assertThat(values.get(0).getValue()).isEqualTo("ghcr.io");
    }

    @Test
    void enforcedNamespacesAreTrimmedAndWithoutDuplicates() {
        assertThat(KyvernoComponent.namespaces(" default, trino ,,default")).containsExactly("default", "trino");
        assertThat(KyvernoComponent.namespaces("")).isEmpty();
    }

    @Test
    void thePoliciesSurviveTheShellTheyAreAppliedThrough() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name", "").startsWith("Windows"));

        // as the policies are written to kubectl by a provisioner, which runs sh, any quote in a policy must not end the word and its \\n must stay
        for (String json : List.of(
            health.emrys.afon.cdk.CdkUtils.toCanonicalJson(KyvernoComponent.imagePolicy(KEY, KyvernoComponent.Mode.AUDIT)),
            health.emrys.afon.cdk.CdkUtils.toCanonicalJson(KyvernoComponent.imagePolicy(KEY, KyvernoComponent.Mode.ENFORCE)),
            "{\"message\":\"the cluster's \\\"cloud\\\" $HOME `date` ''\"}")) {
            Process process = new ProcessBuilder("sh", "-c", KyvernoComponent.writeCommand(json)).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).stripTrailing();
            assertThat(process.waitFor()).isZero();
            assertThat(output).isEqualTo(json);
        }
    }

    @Test
    void thePoliciesHaveNoSingleQuoteToStartWith() {
        for (KyvernoComponent.Mode mode : KyvernoComponent.Mode.values()) {
            assertThat(health.emrys.afon.cdk.CdkUtils.toCanonicalJson(KyvernoComponent.imagePolicy(KEY, mode))).doesNotContain("'");
        }
    }

    @Test
    void everyKyvernoPodIsPinnedToTheTagOfDockerImagesYaml() {
        // attack: an attacker that republishes kyverno/kyverno:v1.19.2 (the mutable appVersion tag the chart renders when no value is set)
        // substitutes the admission controller.  Setting image.tag on every Kyverno pod makes Helm render the tag docker-images.yaml defines,
        // and once --pin records the digest, the reference becomes <tag>@sha256:<digest> which the runtime pulls by digest.
        Map<String, ReleaseSet> byName = asMap(KyvernoComponent.imageValues(DockerImageResolver.asDefined()));

        assertThat(byName).containsOnlyKeys(
            "admissionController.container.image.tag",
            "admissionController.initContainer.image.tag",
            "backgroundController.image.tag",
            "cleanupController.image.tag",
            "reportsController.image.tag",
            "webhooksCleanup.image.tag",
            "crds.migration.image.tag");
        // every Kyverno image in docker-images.yaml is covered, so no component silently falls back to the chart's appVersion
        assertThat(DockerImages.all().values())
            .filteredOn(image -> image.image().startsWith("ghcr.io/kyverno/"))
            .as("Kyverno images in docker-images.yaml")
            .extracting(DockerImageDefinitions.Definition::name)
            .containsExactlyInAnyOrderElementsOf(KyvernoComponent.IMAGE_VALUE_PREFIXES.keySet());
        // and every one is pinned, so none is pulled by its mutable tag alone
        assertThat(byName.values()).allSatisfy(set -> assertThat(set.getValue()).matches("v[0-9.]+@sha256:[0-9a-f]{64}"));
    }

    @Test
    void withARegistryEveryKyvernoImageIsPulledFromItsSignedCopy() {
        // the chart builds <image.registry>/<image.repository>:<image.tag>, and an image's own registry wins over global.image.registry
        String registry = "123456789012.dkr.ecr.eu-west-2.amazonaws.com/emrys";
        Map<String, ReleaseSet> byName = asMap(KyvernoComponent.imageValues(new DockerImageResolver(DockerImages.all(), registry)));

        KyvernoComponent.IMAGE_VALUE_PREFIXES.forEach((name, prefix) -> {
            DockerImageDefinitions.Definition image = DockerImages.all().get(name);
            String pulled = byName.get(prefix + ".registry").getValue() + "/" + byName.get(prefix + ".repository").getValue()
                            + ":" + byName.get(prefix + ".tag").getValue();
            assertThat(pulled).as(name).isEqualTo(image.reference(registry))
                              .startsWith("123456789012.dkr.ecr.eu-west-2.amazonaws.com/emrys/kyverno/");
        });
        assertThat(byName.get("admissionController.container.image.registry").getValue())
            .isEqualTo("123456789012.dkr.ecr.eu-west-2.amazonaws.com");
        assertThat(byName.get("admissionController.container.image.repository").getValue()).isEqualTo("emrys/kyverno/kyverno");
    }

    @Test
    void anImageThatIsNotMirroredKeepsTheRegistryOfTheChart() {
        // without a registry, or for an image with no digest to sign it at, only the tag is set, so global.image.registry still applies
        Map<String, ReleaseSet> byName = asMap(KyvernoComponent.imageValues(DockerImageResolver.asDefined()));
        assertThat(byName.keySet()).allSatisfy(key -> assertThat(key).endsWith(".tag"));

        Map<String, DockerImageDefinitions.Definition> images = new LinkedHashMap<>(DockerImages.all());
        images.put("kyverno", new DockerImageDefinitions.Definition("kyverno", "ghcr.io/kyverno/kyverno", "v1.19.2", null, "upstream", "to pin"));
        Map<String, ReleaseSet> withRegistry = asMap(KyvernoComponent.imageValues(new DockerImageResolver(images, "registry.example/emrys")));
        assertThat(withRegistry).doesNotContainKeys("admissionController.container.image.registry", "admissionController.container.image.repository")
                                .containsKeys("backgroundController.image.registry", "backgroundController.image.repository");
        assertThat(withRegistry.get("admissionController.container.image.tag").getValue()).isEqualTo("v1.19.2");
    }

    @Test
    void withADigestTheKyvernoImageTagCarriesIt() {
        String digest = "sha256:" + "a".repeat(64);
        Map<String, DockerImageDefinitions.Definition> images = new LinkedHashMap<>();
        images.put("kyverno", new DockerImageDefinitions.Definition("kyverno", "ghcr.io/kyverno/kyverno", "v1.19.2", digest, "upstream", null));
        images.put("kyverno-init", new DockerImageDefinitions.Definition("kyverno-init", "ghcr.io/kyverno/kyvernopre", "v1.19.2", null, "upstream", "to pin"));
        images.put("background-controller", new DockerImageDefinitions.Definition("background-controller", "ghcr.io/kyverno/background-controller", "v1.19.2", null, "upstream", "to pin"));
        images.put("cleanup-controller", new DockerImageDefinitions.Definition("cleanup-controller", "ghcr.io/kyverno/cleanup-controller", "v1.19.2", null, "upstream", "to pin"));
        images.put("reports-controller", new DockerImageDefinitions.Definition("reports-controller", "ghcr.io/kyverno/reports-controller", "v1.19.2", null, "upstream", "to pin"));
        images.put("kyverno-readiness-checker", new DockerImageDefinitions.Definition("kyverno-readiness-checker", "ghcr.io/kyverno/readiness-checker", "v1.19.2", null, "upstream", "to pin"));
        images.put("kyverno-cli", new DockerImageDefinitions.Definition("kyverno-cli", "ghcr.io/kyverno/kyverno-cli", "v1.19.2", null, "upstream", "to pin"));

        Map<String, ReleaseSet> byName = asMap(KyvernoComponent.imageValues(new DockerImageResolver(images, "")));

        // the pinned image carries its digest in the tag, so containerd pulls the signed image by digest
        assertThat(byName.get("admissionController.container.image.tag").getValue()).isEqualTo("v1.19.2@" + digest);
        // valid input: images that have no digest yet keep their tag, same as before, so the chart still deploys
        assertThat(byName.get("admissionController.initContainer.image.tag").getValue()).isEqualTo("v1.19.2");
        assertThat(byName.get("webhooksCleanup.image.tag").getValue()).isEqualTo("v1.19.2");
    }

    private static Map<String, ReleaseSet> asMap(List<ReleaseSet> values) {
        return values.stream().collect(Collectors.toMap(ReleaseSet::getName, set -> set, (a, b) -> a, LinkedHashMap::new));
    }
}
