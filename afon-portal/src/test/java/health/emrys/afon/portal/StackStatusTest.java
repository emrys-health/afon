package health.emrys.afon.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static health.emrys.afon.portal.StackStatus.IN_PROGRESS;
import static health.emrys.afon.portal.StackStatus.DOWN;
import static health.emrys.afon.portal.StackStatus.INCOMPLETE;
import static health.emrys.afon.portal.StackStatus.UNKNOWN;
import static health.emrys.afon.portal.StackStatus.UP;
import static org.assertj.core.api.Assertions.assertThat;

class StackStatusTest {

    @TempDir
    private Path cdktf;

    @Test
    void isDownWithNoStateOrNoResourceInIt() throws IOException {
        assertThat(status()).isEqualTo(DOWN);

        state("");
        assertThat(status()).isEqualTo(DOWN);

        state("{\"resources\": [{\"mode\": \"data\", \"instances\": [{}]}, {\"mode\": \"managed\", \"instances\": []}]}");
        assertThat(status()).isEqualTo(DOWN);
    }

    @Test
    void isUpWithAResourceAndIncompleteWithATaintedOne() throws IOException {
        state("{\"resources\": [{\"mode\": \"managed\", \"instances\": [{}]}]}");
        assertThat(status()).isEqualTo(UP);

        state("{\"resources\": [{\"mode\": \"managed\", \"instances\": [{\"status\": \"tainted\"}]}]}");
        assertThat(status()).isEqualTo(INCOMPLETE);
    }

    @Test
    void isInProgressWhileLockedAndUnknownIfItCannotBeRead() throws IOException {
        state("not json");
        assertThat(status()).isEqualTo(UNKNOWN);

        Files.writeString(cdktf.resolve(".terraform.aws-full.tfstate.lock.info"), "{}");
        assertThat(status()).isEqualTo(IN_PROGRESS);
        assertThat(IN_PROGRESS.label()).isEqualTo("in progress");
        assertThat(StackStatus.labelled(IN_PROGRESS.label())).isEqualTo(IN_PROGRESS);
    }

    @Test
    void combinesThoseOfAProjectStack() {
        assertThat(StackStatus.of(List.of(UP, UP))).isEqualTo("up");
        assertThat(StackStatus.of(List.of(UP, DOWN))).isEqualTo("partly up");
        assertThat(StackStatus.of(List.of(DOWN, DOWN))).isEqualTo("down");
        assertThat(StackStatus.of(List.of(UP, INCOMPLETE))).isEqualTo("incomplete");
    }

    private StackStatus status() {
        return StackStatus.of(cdktf, "aws-full");
    }

    private void state(String content) throws IOException {
        Files.writeString(cdktf.resolve("terraform.aws-full.tfstate"), content);
    }
}
