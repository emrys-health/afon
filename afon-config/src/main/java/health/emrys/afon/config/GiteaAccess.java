package health.emrys.afon.config;

import java.util.Locale;
import java.util.Optional;

/**
 * How the members of a TRE reach and sign in to its Gitea, {@code GITEA_ACCESS}.  Whichever it is, Gitea is reachable in the cluster at
 * {@code gitea-http:3000}, as a notebook does.
 */
public enum GiteaAccess {

    /**
     * Gitea is served outside the cluster at the Git subdomain of the Jupyter domain, behind the Pomerium gate, and signs members in with the
     * central identity.  So a member can use its web interface, and read from outside the TRE what they have put in it.  Set with {@code GITEA_ACCESS}, in a project stack.
     */
    OIDC,

    /**
     * Gitea is not served outside the cluster.  The hub gives each member an account and a personal access token when their notebook starts,
     * which the notebook has as its git credential, so members have no web interface and no way to reach Gitea but from their notebook.  The default.
     */
    TOKEN,

    /**
     * Gitea is not served outside the cluster, and has the users of {@code users.csv}, with their passwords.  Set with {@code GITEA_ACCESS}, outside a project.
     */
    PASSWORD;

    /**
     * @return the access that the config sets with {@code GITEA_ACCESS}, else {@link #TOKEN}
     * @throws IllegalStateException if it is none of them, or is one that the stack cannot have: {@link #PASSWORD} in a project stack, whose members
     *                               have no password of their own, and {@link #OIDC} outside one, which has no Git client
     */
    public static GiteaAccess of(AfonPropertyProvider properties) {
        boolean project = isSet(properties, AfonProperty.PROJECT_ID);
        Optional<String> set = isSet(properties, AfonProperty.GITEA_ACCESS)
                               ? Optional.of(properties.getValue(AfonProperty.GITEA_ACCESS).strip()) : Optional.empty();
        if (set.isEmpty()) {
            return TOKEN;
        }
        GiteaAccess access;
        try {
            access = valueOf(set.get().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(AfonProperty.GITEA_ACCESS + " is '" + set.get() + "': it is oidc, token or password");
        }
        if (project && access == PASSWORD) {
            throw new IllegalStateException(AfonProperty.GITEA_ACCESS + " is password, but the members of a project stack have no password: it is oidc or token");
        }
        if (!project && access == OIDC) {
            throw new IllegalStateException(AfonProperty.GITEA_ACCESS + " is oidc, which needs the Git client of a project stack: it is token or password");
        }
        return access;
    }

    /** @return whether Gitea is served at the Git domain, outside the cluster */
    public boolean isServed() {
        return this == OIDC;
    }

    private static boolean isSet(AfonPropertyProvider properties, AfonProperty property) {
        return properties.hasProperty(property) && properties.getValue(property) != null && !properties.getValue(property).isBlank();
    }
}
