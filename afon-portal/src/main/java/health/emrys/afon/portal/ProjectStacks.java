package health.emrys.afon.portal;

import health.emrys.afon.config.GitDomain;
import health.emrys.afon.project.DataProjectStack;
import health.emrys.afon.project.FileProjectStackProvider;
import health.emrys.afon.project.IdentityProjectStack;
import health.emrys.afon.project.ProjectStackRun;
import health.emrys.afon.project.ProjectStackNames;
import health.emrys.afon.project.ProjectStackChecks;
import health.emrys.afon.config.FilePropertyProvider;
import health.emrys.afon.project.ProjectStack;
import health.emrys.afon.project.ProjectStackEnv;
import health.emrys.afon.project.ProjectStackException;
import health.emrys.afon.project.ProjectStackPlan;
import health.emrys.afon.project.TreProjectStack;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.net.URI;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads the project stacks of the Afon home, afresh each time, as the deployer edits their files and brings them up and down.
 */
@Component
class ProjectStacks {

    /**
     * A project stack, or a file that is not a valid one, which has an {@code error}, an unknown status, and no more but its last run.
     *
     * @param warnings what is worth knowing before running it
     * @param lastRun  the last {@code up}, {@code down} or {@code nightly} of it, or {@code null} if none is recorded
     */
    record Summary(String id, String cloud, String role, String env, String identity, List<String> dataProviders, String status, String error,
                   List<String> warnings, LastRun lastRun) {
    }

    /**
     * @param outcome {@code succeeded} or {@code failed}; {@code running} while its process is alive, else {@code did not finish}
     * @param message the errors and warnings that it gave, or {@code null} if none
     * @param resume  the command that carries on from the stage that failed, if the run says what that is, else {@code null}
     */
    record LastRun(String command, String started, String ended, String outcome, String message, String resume) {
    }

    /**
     * @param status that of the stack that the stage deploys, or {@code null} for a stage that has no state: what {@code create} makes, and the registration
     */
    record Stage(String id, String stack, String status) {
    }

    record Commands(String configure, String up, String down) {
    }

    /** A service that a project stack serves, and where. */
    record Link(String label, String url) {
    }

    /**
     * @param links   the services of the project stack whose domains are known
     * @param content the file as it reads, its sections and their values, or {@code null} if it is not YAML
     */
    record Detail(Summary summary, List<Stage> stages, Commands commands, List<Link> links, Object content, String yaml) {
    }

    /** What a run that failed says to resume with. */
    private static final Pattern RESUME = Pattern.compile("Resume with: manage-project-stack (up|down|nightly) ([a-z0-9-]+) --from ([a-z]+(?::[A-Za-z0-9_-]+)?)");

    private final Path home;

    ProjectStacks(PortalSettings settings) {
        this.home = settings.home();
    }

    List<Summary> list() {
        Path projects = home.resolve(FileProjectStackProvider.PROJECTS_DIR);
        if (!Files.isDirectory(projects)) {
            return List.of();
        }
        try (Stream<Path> dirs = Files.list(projects)) {
            return dirs.filter(dir -> Files.isRegularFile(dir.resolve(FileProjectStackProvider.FILE)))
                       .map(dir -> dir.getFileName().toString())
                       .sorted()
                       .map(summaryAmongAll())
                       .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * @return all about the project stack with the id, or empty if it has no file.  A file that is not valid is shown too, to be put right
     * @throws IllegalArgumentException if the id is not a project stack id, which also keeps it from naming a path
     */
    Optional<Detail> find(String id) {
        Path file = FileProjectStackProvider.projectFile(home, id);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Summary summary = summary(id, valid());
        ProjectStack stack = summary.error() == null ? read(id) : null;
        List<Stage> stages = stack == null ? List.of() : stages(stack);
        List<Link> links = stack == null ? List.of() : links(stack);
        try {
            String yaml = Files.readString(file);
            return Optional.of(new Detail(summary, stages, new Commands(command("configure", id), command("up", id), command("down", id)), links, content(yaml), yaml));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<Link> links(ProjectStack stack) {
        if (stack instanceof TreProjectStack tre) {
            List<Link> hub = link("JupyterHub", tre, "JUPYTER_DOMAIN_NAME", tre.tre().domains().get(tre.cloud().name() + "_JUPYTER_DOMAIN_NAME"), "");
            // Git is served at a subdomain of the hub's, so it is known whenever the hub's is
            return hub.stream()
                      .flatMap(link -> Stream.of(link, new Link("Gitea", "https://" + GitDomain.of(URI.create(link.url()).getHost()))))
                      .toList();
        }
        if (stack instanceof DataProjectStack data) {
            return link("Polaris", data, "POLARIS_DOMAIN_NAME", data.domain(), "");
        }
        if (stack instanceof IdentityProjectStack identity) {
            return link("Keycloak admin", identity, "OIDC_DOMAIN_NAME", identity.domain(), "/admin/");
        }
        return List.of();
    }

    /**
     * @param property that of the domain, without the cloud
     * @param named    the domain that the file names, if it does
     * @return the link to the service at its domain, or none if it is not known yet: that of the config that {@code configure} made for the project
     * stack, which is what is deployed, else the one that its file names
     */
    private List<Link> link(String label, ProjectStack stack, String property, String named, String path) {
        Path config = ProjectStackEnv.configDir(home, stack);
        String domain = null;
        if (Files.isDirectory(config)) {
            try {
                domain = new FilePropertyProvider(config.toString(), List.of("afon"), true).getProperties().getProperty(stack.cloud().name() + "_" + property);
            } catch (RuntimeException e) {
                // a config that does not resolve: the file may still name the domain
            }
        }
        if (domain == null || domain.isBlank()) {
            domain = named;
        }
        // a name that is still to be completed, or that would make the link go elsewhere, is not one
        return domain != null && domain.trim().matches("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+") ? List.of(new Link(label, "https://" + domain.trim() + path))
                                                                                          : List.of();
    }

    private static Object content(String yaml) {
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            return new Yaml(new SafeConstructor(options)).load(yaml);
        } catch (YAMLException e) {
            // the summary says what is wrong with the file
            return null;
        }
    }

    private Function<String, Summary> summaryAmongAll() {
        List<ProjectStack> all = valid();
        return id -> summary(id, all);
    }

    /**
     * @return the project stacks whose files are valid, among which one may share an address or a domain with another
     */
    private List<ProjectStack> valid() {
        Path projects = home.resolve(FileProjectStackProvider.PROJECTS_DIR);
        if (!Files.isDirectory(projects)) {
            return List.of();
        }
        try (Stream<Path> dirs = Files.list(projects)) {
            return dirs.filter(dir -> Files.isRegularFile(dir.resolve(FileProjectStackProvider.FILE)))
                       .map(dir -> dir.getFileName().toString())
                       .sorted()
                       .flatMap(id -> {
                           try {
                               return Stream.of(read(id));
                           } catch (IllegalArgumentException | IllegalStateException | ProjectStackException e) {
                               return Stream.<ProjectStack>empty();
                           }
                       })
                       .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Summary summary(String id, List<ProjectStack> all) {
        LastRun lastRun = lastRun(id);
        try {
            ProjectStack stack = read(id);
            List<String> dataProviders = stack instanceof TreProjectStack tre
                ? tre.dataProviders().stream().map(TreProjectStack.DataProvider::projectStack).filter(Objects::nonNull).distinct().toList()
                : List.of();
            String status = StackStatus.of(stages(stack).stream()
                                                        .filter(stage -> stage.status() != null)
                                                        .map(stage -> StackStatus.labelled(stage.status()))
                                                        .toList());
            return new Summary(id, lower(stack.cloud()), lower(stack.role()), stack.env(), stack.identityProjectStack(), dataProviders, status, null,
                               warnings(stack, all), lastRun);
        } catch (IllegalArgumentException | IllegalStateException | ProjectStackException e) {
            return new Summary(id, null, null, null, null, List.of(), StackStatus.UNKNOWN.label(), e.getMessage(), List.of(), lastRun);
        }
    }

    private List<String> warnings(ProjectStack stack, List<ProjectStack> all) {
        List<String> warnings = new ArrayList<>();
        if (!Files.isDirectory(ProjectStackEnv.configDir(home, stack)) || !Files.isDirectory(ProjectStackEnv.cdktfDir(home, stack))) {
            warnings.add("it is not configured: run manage-project-stack configure " + stack.id());
        }
        Path file = FileProjectStackProvider.projectFile(home, stack.id().value());
        if (ProjectStackEnv.fileIsNewerThanItsCopy(home, stack, file)) {
            warnings.add("project.yaml has changed since it was configured, and the stacks deploy from the copy made then: run manage-project-stack configure "
                         + stack.id());
        }
        warnings.addAll(ProjectStackChecks.sharedEgressIp(stack, all, this::egressIp));
        warnings.addAll(ProjectStackNames.domainCollisions(stack, all));
        return warnings;
    }

    /**
     * @return the address the project stack leaves from, reading only the afon properties of the config it is made from, not its secrets
     */
    private String egressIp(ProjectStack stack) {
        try {
            Path made = stack.env() == null ? home.resolve("config") : ProjectStackEnv.envConfigDir(home, stack.env());
            Path env = ProjectStackEnv.configMadeFrom(home, stack, made);
            return ProjectStackChecks.egressIp(stack, () -> new FilePropertyProvider(env.toString(), List.of("afon"), true).getProperties());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private LastRun lastRun(String id) {
        return ProjectStackRun.read(ProjectStackRun.file(home, id))
                              .map(run -> new LastRun(run.command(), run.started(), run.ended(), outcome(run), run.message(), resume(id, run.message())))
                              .orElse(null);
    }

    /**
     * @return the command to resume with that the message names, made again from its parts, so that nothing else that the message has is in it
     */
    private String resume(String id, String message) {
        if (message == null) {
            return null;
        }
        Matcher matcher = RESUME.matcher(message);
        String resume = null;
        // the last that is said, as that is where the run stopped
        while (matcher.find()) {
            if (matcher.group(2).equals(id)) {
                resume = command(matcher.group(1), id) + " --from " + matcher.group(3);
            }
        }
        return resume;
    }

    private static String outcome(ProjectStackRun run) {
        if (run.status() != null) {
            return run.status() == 0 ? "succeeded" : "failed";
        }
        return ProcessHandle.of(run.pid()).filter(ProcessHandle::isAlive).isPresent() ? "running" : "did not finish";
    }

    private ProjectStack read(String id) {
        return FileProjectStackProvider.forProjectStack(home, id).getProjectStack();
    }

    private List<Stage> stages(ProjectStack projectStack) {
        Path cdktfDir = ProjectStackEnv.cdktfDir(home, projectStack);
        return ProjectStackPlan.of(projectStack).stages().stream()
                               .map(stage -> {
                                   boolean hasState = stage.stack() != null && stage.id() != ProjectStackPlan.StageId.CREATE;
                                   return new Stage(lower(stage.id()), stage.stack() == null ? null : stage.stack().toString(),
                                                    hasState ? StackStatus.of(cdktfDir, stage.stack().toString()).label() : null);
                               })
                               .toList();
    }

    /**
     * @return the command that the deployer types, which names the launcher without its dir, see {@code /api/cli}, and the Afon home only if it is
     * not the one that the launcher takes by default
     */
    private String command(String action, String id) {
        String homeOption = home.equals(Path.of(System.getProperty("user.home"), ".afon")) ? "" : " --home " + quoted(home);
        return "afon-cli.sh" + homeOption + " manage-project-stack " + action + " " + id;
    }

    private static String quoted(Path path) {
        String text = path.toString();
        return text.matches("[A-Za-z0-9_./-]+") ? text : "'" + text.replace("'", "'\\''") + "'";
    }

    private static String lower(Object value) {
        return value.toString().toLowerCase(Locale.ROOT);
    }
}
