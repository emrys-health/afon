package health.emrys.afon.portal;

import health.emrys.afon.config.StackStatus;
import health.emrys.afon.config.StackId;
import health.emrys.afon.project.FileProjectStackProvider;
import health.emrys.afon.project.ProjectStackRun;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the stacks of non-project mode, those that {@code manage-stack} deploys, afresh each time, from the tofu states of the envs of the Afon home:
 * {@code <home>/cdktf-<env>}, else {@code <home>/cdktf} where envs are not used.  The cdktf dir of a project stack is not an env.
 */
@Component
class Stacks {

    /**
     * @param env     the env whose cdktf dir has the state, or {@code null} for {@code <home>/cdktf} that is not a link to a {@code cdktf-<env>}
     * @param id      {@code <cloud>-<name>}
     * @param current whether it is that of the env switched to
     * @param lastRun the last {@code setup}, {@code deploy} or {@code delete} of it, or {@code null} if none is recorded
     * @param links   the services of the stack whose domains the config of its env names
     */
    record Summary(String env, String id, String cloud, String status, boolean current, Commands commands,
                   ProjectStacks.LastRun lastRun, List<Links.Link> links) {
    }

    record Commands(String setup, String deploy, String delete, String validate) {
    }

    /**
     * @param current whether it is the env switched to
     * @param name    the env, or {@code null} for {@code <home>/cdktf} that is not a link to a {@code cdktf-<env>}
     */
    record Env(String name, boolean current) {
    }

    private static final String CDKTF = "cdktf";

    /** What a stack id of a state looks like. */
    static final String ID = "(?:aws|azure|gcp)-[A-Za-z0-9_-]+";

    /** A state, its backup, which is what is left of a stack that was deleted, or its lock, or the record of a run, which may have failed before there was a state. */
    private static final Pattern STATE = Pattern.compile("(?:\\.?terraform\\.(?<state>%1$s)\\.tfstate(\\.backup|\\.lock\\.info)?|(?<run>%1$s)(?<!-all)\\.last-run)"
                                                             .formatted(ID));

    /** What a run that failed says to resume with. */
    private static final Pattern FAILED_STEP = Pattern.compile("Failed at step ([A-Za-z0-9_.:-]+): ");

    private final Path home;

    Stacks(PortalSettings settings) {
        this.home = settings.home();
    }

    /**
     * @return the stacks of each env that have a state, or had one, by env and id
     */
    List<Summary> list() {
        return envs().stream().flatMap(env -> ofEnv(env.name(), dirOf(env.name()))).toList();
    }

    /**
     * @return the envs, with or without stacks
     */
    List<Env> envs() {
        Path current = home.resolve(CDKTF);
        // a link to a cdktf-<env> is that to the env switched to, whose dir is listed by its own name, one to elsewhere is not
        boolean isToNamed = names(home).anyMatch(name -> name.startsWith(CDKTF + "-") && isSame(current, home.resolve(name)));
        Stream<Env> unnamed = isToNamed || !Files.isDirectory(current) ? Stream.empty() : Stream.of(new Env(null, true));
        return Stream.concat(unnamed, named().stream().map(env -> new Env(env, isSame(current, dirOf(env))))).toList();
    }

    private Path dirOf(String env) {
        return home.resolve(Objects.isNull(env) ? CDKTF : CDKTF + "-" + env);
    }

    private List<String> named() {
        String prefix = CDKTF + "-";
        return names(home).filter(name -> name.startsWith(prefix) && Files.isDirectory(home.resolve(name)))
                          .map(name -> name.substring(prefix.length()))
                          .filter(env -> !Files.isRegularFile(home.resolve(FileProjectStackProvider.PROJECTS_DIR).resolve(env)
                                                                  .resolve(FileProjectStackProvider.FILE)))
                          .sorted()
                          .toList();
    }

    private Stream<Summary> ofEnv(String env, Path cdktfDir) {
        boolean current = isSame(home.resolve(CDKTF), cdktfDir);
        return names(cdktfDir).map(STATE::matcher)
                              .filter(Matcher::matches)
                              .map(matcher -> Objects.requireNonNullElse(matcher.group("state"), matcher.group("run")))
                              .distinct()
                              .sorted()
                              .map(id -> new Summary(env, id, StackId.parse(id).cloud().name().toLowerCase(Locale.ROOT),
                                                     StackStatus.of(cdktfDir, id).label(), current, commands(env, id),
                                                     lastRun(env, cdktfDir, id), links(env, id)));
    }

    /**
     * @return the last run of the stack, or that on every stack of its cloud if that started later, as deleting {@code <cloud>-all} does
     */
    private ProjectStacks.LastRun lastRun(String env, Path cdktfDir, String id) {
        String all = id.substring(0, id.indexOf('-')) + "-all";
        Optional<ProjectStackRun> own = ProjectStackRun.read(cdktfDir.resolve(id + ".last-run"));
        Optional<ProjectStackRun> ofAll = ProjectStackRun.read(cdktfDir.resolve(all + ".last-run"));
        boolean isOfAll = ofAll.isPresent() && own.map(run -> run.started().compareTo(ofAll.get().started()) < 0).orElse(true);
        return (isOfAll ? ofAll : own).map(run -> new ProjectStacks.LastRun(run.command(), run.started(), run.ended(), ProjectStacks.outcome(run), run.message(),
                                                                          resume(env, isOfAll ? all : id, run)))
                                      .orElse(null);
    }

    /**
     * @return the command to resume with that the message of a failed run names, made again from its parts, so that nothing else that the message has is in it
     */
    private String resume(String env, String id, ProjectStackRun run) {
        String action = run.command().split(" ")[0];
        if (run.message() == null || !List.of("setup", "deploy", "delete").contains(action)) {
            return null;
        }
        Matcher matcher = FAILED_STEP.matcher(run.message());
        String step = null;
        while (matcher.find()) {
            step = matcher.group(1);
        }
        return step == null ? null : Cli.of(home) + envOption(env) + " manage-stack " + action + " " + id + " " + step;
    }

    /**
     * What a stack serves is told by its name, as those of {@code stacks.yaml} are: a stack of another name has no links.
     */
    private List<Links.Link> links(String env, String id) {
        Properties properties = Links.properties(home.resolve(Objects.isNull(env) ? "config" : "config-" + env));
        String cloud = id.substring(0, id.indexOf('-')).toUpperCase(Locale.ROOT) + "_";
        String name = id.substring(id.indexOf('-') + 1);
        boolean all = name.equals("full") || name.equals("snowflake");
        List<Links.Link> links = new ArrayList<>();
        if (all) {
            links.addAll(Links.hub(properties, cloud + "JUPYTER_DOMAIN_NAME", null));
        }
        if (all || name.equals("polaris")) {
            links.addAll(Links.link("Polaris", properties, cloud + "POLARIS_DOMAIN_NAME", null, ""));
        }
        // a full stack uses a Keycloak of its own unless it is told of an external one
        if (name.equals("keycloak") || all && !Boolean.parseBoolean(properties.getProperty(cloud + "KEYCLOAK_EXTERNAL"))) {
            links.addAll(Links.link("Keycloak admin", properties, cloud + "OIDC_DOMAIN_NAME", null, "/admin/"));
        }
        return links;
    }

    private Commands commands(String env, String id) {
        String cli = Cli.of(home) + envOption(env) + " manage-stack ";
        return new Commands(cli + "setup " + id, cli + "deploy " + id, cli + "delete " + id, cli + "validate " + id);
    }

    /**
     * @return the option switching to the env, which switches its config too if it has one, or none for the dirs that are not an env's
     */
    private String envOption(String env) {
        if (Objects.isNull(env)) {
            return "";
        }
        String option = Files.isDirectory(home.resolve("config-" + env)) ? " --env " : " --cdktf-env ";
        return option + Cli.quoted(env);
    }

    private static boolean isSame(Path link, Path dir) {
        try {
            return Files.exists(link) && Files.isSameFile(link, dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Stream<String> names(Path dir) {
        if (!Files.isDirectory(dir)) {
            return Stream.empty();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).toList().stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
