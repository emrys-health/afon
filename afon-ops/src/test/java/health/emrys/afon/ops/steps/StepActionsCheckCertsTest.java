package health.emrys.afon.ops.steps;

import health.emrys.afon.config.StackId;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepActionsCheckCertsTest {

    private final StepActions missing = new StepActions() {
        @Override
        protected void runCertCheck(String cloud, StackId stackId) {
            throw new RuntimeException("not cached");
        }
    };

    @Test
    void stopsOnAMissingCertUnlessUncachedOnesAreAllowed() {
        assertThatThrownBy(() -> missing.checkCerts(StackId.parse("azure-full"), false))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("azure-issue-cert").hasMessageContaining("CERTS_UNCACHED_ALLOWED");
        assertThatCode(() -> missing.checkCerts(StackId.parse("azure-full"), true)).doesNotThrowAnyException();
    }
}
