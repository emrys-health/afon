package health.emrys.afon.cdk.components;

import health.emrys.afon.cdk.StackContext;
import health.emrys.afon.cdk.StackComponent;

import io.cdktn.cdktn.ITerraformDependable;
import health.emrys.afon.cdk.CloudPlatform;
import health.emrys.afon.cdk.configs.ProjectTrust;
import health.emrys.afon.cdk.configs.SparkNames;
import health.emrys.afon.cdk.configs.SparkWorkloads;

import java.util.ArrayList;
import java.util.List;

import static health.emrys.afon.security.keycloak.KeyCloakConfigurer.internalRealmUrl;

/**
 * The Spark cluster and the Spark Connect application, which the {@link SparkOperatorComponent} launches.
 */
public class SparkComponent implements StackComponent {

    @Override
    public List<Class<? extends StackComponent>> requires() {
        return List.of(SparkOperatorComponent.class);
    }


    @Override
    public void deploy(StackContext context) {
        CloudPlatform platform = context.platform();
        List<ITerraformDependable> dependsOn = new ArrayList<>(platform.getDependables());
        dependsOn.add(context.require(SparkOperatorComponent.class).operatorReady());
        // the realm whose tokens Trino takes too, see TrinoComponent
        String realmUrl = internalRealmUrl(context.properties().getOidcDomainName(platform.cloud()), "https");
        new SparkWorkloads(SparkNames.from(context.properties()), context.images(), realmUrl, ProjectTrust.of(context.properties()),
                           SparkWorkloads.driverStartTimeout(context.properties())).deploy(context.stack(), platform.cloud(), dependsOn);
    }
}
