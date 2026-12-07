package health.emrys.afon.config;

/**
 * The claim of a user's tokens that makes them a member of the TRE, and the value that it must list: what the gate and JupyterHub admit by, so that
 * members are added and removed in the identity, without redeploying.
 * <p>
 * Outside a project it is the member role of the env's browser client, {@link #ROLE} in {@link #CLAIM}.  For a project stack's TRE it is the claim
 * that its tokens name the project stack in.
 */
public record MemberClaim(String claim, String value) {

    /** The claim listing the browser client's roles of a user, outside a project. */
    public static final String CLAIM = "afon_roles";
    /** The browser client's role of a member, outside a project. */
    public static final String ROLE  = "member";

    public static MemberClaim of(AfonPropertyProvider properties) {
        String projectStack = properties.getValue(AfonProperty.PROJECT_ID, "");
        if (projectStack.isBlank()) {
            return new MemberClaim(CLAIM, ROLE);
        }
        String claim = properties.getValue(AfonProperty.OIDC_PROJECT_CLAIM, "");
        return new MemberClaim(claim.isBlank() ? "project" : claim.trim(), projectStack.trim());
    }
}
