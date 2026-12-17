package health.emrys.afon.config;

/**
 * The domain that a TRE's Git is served at in a project stack: the {@value #LABEL} subdomain of its Jupyter domain, so that it needs no setting of its
 * own, as the Pomerium gate's {@code auth.} has none.  A separate origin from JupyterHub's, so that content in one cannot act on the other.
 */
public final class GitDomain {

    public static final String LABEL = "git";

    private GitDomain() {
    }

    /** @return the Git domain of the TRE whose JupyterHub is served at the given domain */
    public static String of(String jupyterDomain) {
        return LABEL + "." + jupyterDomain;
    }
}
