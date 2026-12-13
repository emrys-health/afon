package health.emrys.afon.portal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BrowserTest {

    private static final String URL = "http://127.0.0.1:8470/login?token=t";

    @Test
    void opensWithTheCommandOfTheOs() {
        assertThat(Browser.command("Mac OS X", URL)).containsExactly("open", URL);
        assertThat(Browser.command("Linux", URL)).containsExactly("xdg-open", URL);
        assertThat(Browser.command("Windows 11", URL)).containsExactly("rundll32", "url.dll,FileProtocolHandler", URL);
    }
}
