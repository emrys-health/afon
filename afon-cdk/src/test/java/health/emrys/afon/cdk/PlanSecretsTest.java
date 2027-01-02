package health.emrys.afon.cdk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanSecretsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path stackDir;

    private Map<String, String> values;

    private JsonNode seal(String plan) throws IOException {
        Files.writeString(stackDir.resolve("cdk.tf.json"), plan);
        values = PlanSecrets.seal(stackDir, List.of("dummy-password"));
        return MAPPER.readTree(stackDir.resolve("cdk.tf.json").toFile());
    }

    @Test
    void shouldTakeOutTheDataOfSecretsAndTheValuesThatHoldASecret() throws IOException {
        JsonNode plan = seal("""
            {"resource": {"kubernetes_secret": {"db": {"data": {"user": "admin", "script": "echo $${HOME}", "id": "${aws_x.y.id}"}}},
                          "helm_release": {"app": {"values": ["password: dummy-password", "size: 1"], "name": "app"}}}}
            """);

        String text = plan.path("resource").toString();
        assertFalse(text.contains("admin"));
        assertFalse(text.contains("dummy-password"));
        assertTrue(text.contains("${aws_x.y.id}"));
        assertEquals("app", plan.path("resource").path("helm_release").path("app").path("name").asText());
        assertEquals(3, values.size());
        assertTrue(values.containsValue("echo ${HOME}"));
        assertEquals(3, plan.path("variable").size());
    }

    @Test
    void shouldNeedNoValuesForAPlanWithoutSecretVariables() throws IOException {
        seal("""
            {"resource": {"null_resource": {"a": {"triggers": {"c": "plain"}}}}}
            """);

        assertTrue(ComposedStack.planVariables(stackDir, () -> null, () -> null).isEmpty());
    }

    @Test
    void shouldFailOnASecretInATemplate() {
        assertThrows(IllegalStateException.class, () -> seal("""
            {"resource": {"null_resource": {"a": {"triggers": {"c": "dummy-password ${aws_x.y.id}"}}}}}
            """));
    }
}
