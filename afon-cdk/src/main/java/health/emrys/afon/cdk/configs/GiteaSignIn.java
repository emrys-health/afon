package health.emrys.afon.cdk.configs;

import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.GitDomain;
import health.emrys.afon.config.GiteaAccess;
import health.emrys.afon.config.MemberClaim;

import java.util.Optional;

import static health.emrys.afon.config.AfonProperty.OIDC_GIT_AUDIENCE;
import static health.emrys.afon.config.AfonProperty.OIDC_GIT_CLIENT_SECRET;
import static health.emrys.afon.config.AfonProperty.PROJECT_ID;

/**
 * How the Gitea of a project stack's TRE signs its members in: with the project stack's Git client of the central identity, whose login admits only
 * the members, after a second factor, at the Git subdomain of the Jupyter domain.  Outside a project stack there is none, and Gitea keeps the users
 * of {@code users.csv}, with their passwords.
 *
 * @param domain       the domain Gitea is served at, through the Pomerium gate
 * @param clientId     the Git client, {@code OIDC_GIT_AUDIENCE}
 * @param clientSecret its secret, {@code OIDC_GIT_CLIENT_SECRET}
 * @param issuer       the issuer of the central identity
 * @param member       the claim that makes a user a member of the project stack
 */
public record GiteaSignIn(String domain, String clientId, String clientSecret, String issuer, MemberClaim member) {

    /** @return whether the config is that of a project stack, which has a {@code PROJECT_ID} that is not blank */
    public static boolean isProject(AfonPropertyProvider properties) {
        return ProjectTrust.valueOf(properties, PROJECT_ID).isPresent();
    }

    /**
     * @param issuer       the issuer of the central identity
     * @param jupyterDomain the domain of the TRE's JupyterHub
     * @return the sign-in of a project stack's Gitea, or nothing where its access is not {@link GiteaAccess#OIDC}
     * @throws IllegalStateException if a project stack's config lacks what the sign-in needs, as Gitea would otherwise let its users in by password
     */
    static Optional<GiteaSignIn> of(AfonPropertyProvider properties, String issuer, String jupyterDomain) {
        if (GiteaAccess.of(properties) != GiteaAccess.OIDC) {
            return Optional.empty();
        }
        Optional<String> clientId = ProjectTrust.valueOf(properties, OIDC_GIT_AUDIENCE);
        Optional<String> secret   = ProjectTrust.valueOf(properties, OIDC_GIT_CLIENT_SECRET);
        if (clientId.isEmpty() || secret.isEmpty() || issuer == null || issuer.isBlank() || jupyterDomain == null || jupyterDomain.isBlank()) {
            throw new IllegalStateException("The Gitea of a project stack signs its members in with the project stack's Git client, which needs "
                                            + OIDC_GIT_AUDIENCE + ", " + OIDC_GIT_CLIENT_SECRET + ", the OIDC issuer and the Jupyter domain: run "
                                            + "manage-project-stack configure again");
        }
        return Optional.of(new GiteaSignIn(GitDomain.of(jupyterDomain), clientId.get(), secret.get(), issuer.replaceAll("/+$", ""),
                                           MemberClaim.of(properties)));
    }
}
