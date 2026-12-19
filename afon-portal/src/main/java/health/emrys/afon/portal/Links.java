package health.emrys.afon.portal;

import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.config.GitDomain;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * The links to the services of a stack, at the domains that its config names.
 */
final class Links {

    /** A service that a stack serves, and where. */
    record Link(String label, String url) {
    }

    private Links() {
    }

    /**
     * @return the afon properties of the config dir, none if there is no such dir or it does not resolve.  The secrets are not read
     */
    static Properties properties(Path config) {
        if (config != null && Files.isDirectory(config)) {
            try {
                return new FilePropertyProvider(config.toString(), List.of("afon"), true).getProperties();
            } catch (RuntimeException e) {
                // a config that does not resolve
            }
        }
        return new Properties();
    }

    /**
     * @param property that of the domain, with the cloud
     * @param named    the domain to use if the config does not name one, or {@code null}
     * @return the link to the service at its domain, or none if it is not known
     */
    static List<Link> link(String label, Properties properties, String property, String named, String path) {
        String domain = properties.getProperty(property);
        if (domain == null || domain.isBlank()) {
            domain = named;
        }
        // a name that is still to be completed, or that would make the link go elsewhere, is not one
        return domain != null && domain.trim().matches("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+") ? List.of(new Link(label, "https://" + domain.trim() + path))
                                                                                          : List.of();
    }

    /**
     * @return the links to the hub at its domain and, with {@code GITEA_ACCESS=oidc}, to Git, which is then served at a subdomain of it: else Gitea is
     * reached from within the cluster only
     */
    static List<Link> hub(Properties properties, String property, String named) {
        boolean served = "oidc".equalsIgnoreCase(properties.getProperty("GITEA_ACCESS", "").strip());
        return link("JupyterHub", properties, property, named, "").stream()
                                                                 .flatMap(link -> served ? Stream.of(link, new Link("Gitea", "https://" + GitDomain.of(URI.create(link.url()).getHost())))
                                                                                        : Stream.of(link))
                                                                 .toList();
    }
}
