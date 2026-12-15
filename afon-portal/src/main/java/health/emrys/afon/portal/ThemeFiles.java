package health.emrys.afon.portal;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.time.Duration;

/**
 * Serves the files of the portal part of the theme at {@code /theme}, which needs no sign in, and its icon at {@code /favicon.ico}.
 */
@Configuration
class ThemeFiles implements WebMvcConfigurer {

    private static final CacheControl ICONS = CacheControl.maxAge(Duration.ofMinutes(5));

    private final PortalTheme theme;

    ThemeFiles(PortalTheme theme) {
        this.theme = theme;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // never cached, as for the files of the frontend: another launch may have another theme at the same paths
        registry.addResourceHandler("/theme/**").addResourceLocations(theme.location()).setCacheControl(CacheControl.noStore());
        // the icon for a few minutes, in place of never, as the other files: a browser may not keep what is no-store, and Safari was slow to show an icon
        registry.addResourceHandler("/theme/images/favicon.*").addResourceLocations(theme.location() + "images/")
                .setCacheControl(ICONS);
        // browsers, Safari above all, ask for the icon at the root whatever the page links to
        registry.addResourceHandler("/favicon.ico").addResourceLocations(theme.location()).setCacheControl(ICONS)
                .resourceChain(false).addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        return super.getResource("images/favicon.ico", location);
                    }
                });
    }
}
