package health.emrys.afon.ops.synth;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;

/**
 * The cloud CLI command that deletes a resource of a stack, by the names that the synthesised plan of the stack ({@code cdk.tf.json})
 * gives it, for a resource that the tofu state does not record, so tofu cannot destroy it.
 * <p>
 * Only for the resources that one command deletes by name: those that other resources depend on, such as a VPC or the policies
 * of an IAM role, are left to the {@code <cloud>-cluster-cleanup} command, which deletes what hangs from them first.
 * Nothing is given for what the plan does not state, ie that tofu works out.
 */
public final class CloudDeletes {

    private CloudDeletes() {
    }

    /**
     * @param plan    the synthesised plan of the stack
     * @param type    the type of the resource, eg {@code azurerm_kubernetes_cluster}
     * @param id      the id that the plan gives the resource, which follows its type
     * @return the command that deletes the resource, if it can be told
     */
    public static Optional<String> of(JsonNode plan, String type, String id) {
        JsonNode resource = plan.path("resource").path(type).path(id);
        String name = literal(resource.path("name"));
        return switch (type) {
            case "azurerm_kubernetes_cluster" -> azure(plan, resource, name, "aks delete", "--yes");
            case "azurerm_virtual_network" -> azure(plan, resource, name, "network vnet delete", "");
            case "azurerm_user_assigned_identity" -> azure(plan, resource, name, "identity delete", "");
            case "aws_eks_cluster" -> name.isEmpty() ? Optional.empty()
                : Optional.of("aws eks delete-cluster --name " + name + region(plan));
            case "google_container_cluster" -> literal(resource.path("location")).isEmpty() ? Optional.empty()
                : google(plan, "container clusters delete " + name + " --location " + literal(resource.path("location")), name);
            case "google_compute_network" -> google(plan, "compute networks delete " + name, name);
            case "google_service_account" -> {
                String account = literal(resource.path("account_id"));
                String project = project(plan);
                yield account.isEmpty() || project.isEmpty() ? Optional.empty()
                    : Optional.of("gcloud iam service-accounts delete " + account + "@" + project + ".iam.gserviceaccount.com --project "
                    + project + " --quiet");
            }
            default -> Optional.empty();
        };
    }

    private static Optional<String> azure(JsonNode plan, JsonNode resource, String name, String verb, String flags) {
        String group = resourceGroup(plan, resource.path("resource_group_name"));
        if (name.isEmpty() || group.isEmpty()) {
            return Optional.empty();
        }
        String subscription = literal(plan.path("provider").path("azurerm").path(0).path("subscription_id"));
        return Optional.of(("az " + verb + " --resource-group " + group + " --name " + name
            + (subscription.isEmpty() ? "" : " --subscription " + subscription) + " " + flags).strip());
    }

    private static Optional<String> google(JsonNode plan, String command, String name) {
        String project = project(plan);
        if (name.isEmpty() || project.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("gcloud " + command + " --project " + project + " --quiet");
    }

    private static String region(JsonNode plan) {
        String region = literal(plan.path("provider").path("aws").path(0).path("region"));
        return region.isEmpty() ? "" : " --region " + region;
    }

    private static String project(JsonNode plan) {
        return literal(plan.path("provider").path("google").path(0).path("project"));
    }

    private static String resourceGroup(JsonNode plan, JsonNode value) {
        String text = value.asText("");
        String prefix = "${data.azurerm_resource_group.";
        if (text.startsWith(prefix) && text.endsWith(".name}")) {
            String id = text.substring(prefix.length(), text.length() - ".name}".length());
            return literal(plan.path("data").path("azurerm_resource_group").path(id).path("name"));
        }
        return literal(value);
    }

    private static String literal(JsonNode value) {
        String text = value.asText("");
        return text.contains("${") ? "" : text;
    }
}
