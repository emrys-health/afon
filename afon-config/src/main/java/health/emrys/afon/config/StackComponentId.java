package health.emrys.afon.config;

/**
 * The kinds of component that the stacks are composed of, each with the name by which the stacks file refers to it.  What creates each of them is
 * registered in {@code StackComponents}.
 */
public enum StackComponentId {

    KEYCLOAK("Keycloak"),
    POLARIS("Polaris"),
    JUPYTER("Jupyter"),
    NETWORK_POLICIES("NetworkPolicies"),
    SPARK_OPERATOR("SparkOperator"),
    SPARK("Spark"),
    CRD_CLEANUP("CrdCleanup"),
    TRINO("Trino"),
    MONITORING("Monitoring"),
    TETRAGON("Tetragon"),
    KYVERNO("Kyverno"),
    LOGGING("Logging"),
    GIT("Git"),
    SNOWFLAKE("Snowflake");

    private final String name;

    StackComponentId(String name) {
        this.name = name;
    }

    /**
     * @return the name in the stacks file
     */
    public String toString() {
        return name;
    }
}
