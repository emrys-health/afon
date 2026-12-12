package health.emrys.afon.config;

import java.util.Arrays;
import java.util.Optional;

/**
 * The role that a stack, or a project stack, plays, which code depends on rather than on its id, so the ids and the
 * components of the stacks are free to change:
 * <ul>
 *     <li>{@link #DATA}: the data provider, ie the catalog provider, eg Polaris, on its own.  As a project stack, a Data
 *         Provider: the Polaris that holds the catalogs that the TREs read.  It has no clients, group or members in the
 *         central identity, and, as the data it holds, lives until it is taken down on purpose, not a day.  The Data
 *         Provider is another organisation in practice, which runs it with its own credentials, so the file is the Data
 *         Provider's;</li>
 *     <li>{@link #IDENTITY}: the identity provider on its own, eg Keycloak.  As a project stack, the central identity, which
 *         every TRE project stack uses to sign in.  It has no Data Providers, clients or members, and lives until it is
 *         closed, not a day.  It is the project stack that holds the egress IP that the identity leaves from, its own, so
 *         that what it depends on, eg its database, allowlists one address that does not change when it is rebuilt;</li>
 *     <li>{@link #TRE}: the trusted research environment, ie the stack of all the components.  As a project stack, one with
 *         its identity registered in the central identity, its Data Providers, and its Git.</li>
 * </ul>
 * A stack is given its role in the stacks file, with {@code role:}.  A cloud has at most one stack with a role, and a stack
 * has at most one role.  Stacks with none, eg one added in the stacks file, are managed all the same, but no code looks for
 * them by role.
 * <p>
 * A project stack is given its role in its file, with {@code projectStack.role}, and always has one, {@link #TRE} if the file
 * gives none.  What the file defines, and which stack it deploys, depend on it.  One identity project stack coexists with any
 * number of TRE project stacks, all made from the same env if the deployer wants, as each has its own config and state.
 */
public enum StackRole {

    DATA("data"),
    IDENTITY("identity"),
    TRE("tre");

    /**
     * What {@link #DATA} was called, which files and commands written for it still use.  Deprecated.
     */
    private static final String CATALOG_ALIAS = "catalog";

    private final String value;

    StackRole(String value) {
        this.value = value;
    }

    /**
     * @return the role as it is in the stacks file, in lower case
     */
    public String value() {
        return value;
    }

    /**
     * @return the role with the value, or empty if there is none; {@code catalog} is taken as {@link #DATA}
     */
    public static Optional<StackRole> of(String value) {
        String named = CATALOG_ALIAS.equals(value) ? DATA.value : value;
        return Arrays.stream(values()).filter(role -> role.value.equals(named)).findFirst();
    }

    @Override
    public String toString() {
        return value;
    }
}
