package health.emrys.afon.security;

/**
 * The names of the Polaris principal roles, shared by what grants them in Polaris and what puts them in the tokens of the identity provider: the two must
 * agree, as Polaris activates only the principal roles that a token names, none if it names none, and refuses, with HTTP 401, a token that names one that
 * its principal has not been granted.
 */
public class PolarisPrincipalRoles {

    /** What a role of a token starts with for Polaris to take it as a principal role. */
    public static final String TOKEN_ROLE_PREFIX = "PRINCIPAL_ROLE:";

    /** The built-in principal role of the Polaris admin, the only one that its bootstrap grants. */
    public static final String SERVICE_ADMIN = "service_admin";

    private PolarisPrincipalRoles() {
    }

    /** @return the principal role of the user alone, granted the catalog roles of the catalogs that they are authorised for */
    public static String ofUser(String username) {
        return username + "Principal";
    }

    /** @return the role as a token names it, eg {@code PRINCIPAL_ROLE:willPrincipal} */
    public static String tokenRole(String principalRole) {
        return TOKEN_ROLE_PREFIX + principalRole;
    }
}
