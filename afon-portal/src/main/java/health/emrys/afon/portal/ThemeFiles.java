package health.emrys.afon.portal;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the files of the portal part of the theme at {@code /theme}, which needs no sign in.
 */
@Configuration
class ThemeFiles implements WebMvcConfigurer {

    private final PortalTheme theme;

    ThemeFiles(PortalTheme theme) {
        this.theme = theme;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // never cached, as for the files of the frontend: another launch may have another theme at the same paths
        registry.addResourceHandler("/theme/**").addResourceLocations(theme.location()).setCacheControl(CacheControl.noStore());
    }
}
