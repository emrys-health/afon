package health.emrys.afon.ops.smoke;

import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.AfonProperty;
import health.emrys.afon.config.AfonPropertyProvider;
import health.emrys.afon.config.GitDomain;
import health.emrys.afon.config.GiteaAccess;
import health.emrys.afon.ops.project.GiteaTokens;
import health.emrys.afon.ops.kube.Credentials;
import health.emrys.afon.ops.kube.ExecResult;
import health.emrys.afon.ops.kube.KubeClient;
import health.emrys.afon.ops.kube.commands.PodCommand;
import health.emrys.afon.ops.kube.tools.JupyterHubSpawner;
import health.emrys.afon.ops.kube.tools.UserPod;
import health.emrys.afon.ops.project.SmokeMemberCredentials;
import health.emrys.afon.ops.smoke.config.SmokeConfig;
import health.emrys.afon.project.FileProjectStackProvider;
import health.emrys.afon.project.ProjectStackEnv;
import health.emrys.afon.security.keycloak.KeyCloakMemberLogin;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static health.emrys.afon.ops.smoke.config.SmokeConfig.smokeTestProperties;
import static java.lang.String.format;

/**
 * Checks, from a notebook pod, that git reaches Gitea and that only the right credential does.  With {@code GITEA_ACCESS=token}, as the user of the pod, with the
 * token that the hub gave it.  Otherwise, outside a project stack, as {@code USER_ID}, with their password of
 * {@code users.csv}.  In a project stack, as the smoke member, who signs in to Gitea through the gate and the central identity, with their second factor, and uses a
 * personal access token that they make there, as their password is refused.
 */
public class GitSmokeMain {

    private static final Logger logger = LoggerFactory.getLogger(GitSmokeMain.class);

    public static void main(String[] args) {
        GitSmokeMain         app        = new GitSmokeMain(smokeTestProperties());
        try {
            List<String> errors = app.checkGit();
            if (errors.isEmpty()) {
                logger.info("Smoke test passes");
            } else {
                String errorMsg = String.join("\n", errors);
                logger.error("Errors:\n{}", errorMsg);
                throw new RuntimeException(errorMsg);
            }
        } catch (Exception e) {
            logger.error("Trouble at t' mill", e);
            throw new RuntimeException(e);
        }
    }

    static final String GITEA     = "gitea-http:3000";
    static final String TEST_REPO = "test-repo";

    /** How many times a call that Gitea answers with a server error is made, as it can do that on the first requests to a Gitea that has just started. */
    static final int    ATTEMPTS     = 5;
    static final long   DELAY_MILLIS = 5_000;
    private static final Pattern SERVER_ERROR = Pattern.compile("error: 5\\d\\d\\b");

    @FunctionalInterface
    interface Call {
        ExecResult run() throws Exception;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** Deletes the repository at the URL, as the user, with python as the Jupyter pod has no curl: the URL, user and password are its arguments. */
    private static final String DELETE_REPO_SCRIPT = String.join("\n",
        "import sys, base64, urllib.request",
        "url, user, password = sys.argv[1:4]",
        "request = urllib.request.Request(url, method='DELETE')",
        "request.add_header('Authorization', 'Basic ' + base64.b64encode((user + ':' + password).encode()).decode())",
        "print(urllib.request.urlopen(request).status)");

    /** Prints the login of the user of the token, with python as the Jupyter pod has no curl: the URL and the length of the token are its arguments, the token its input. */
    private static final String LOGIN_SCRIPT = String.join("\n",
        "import sys, json, urllib.request",
        "url, token = sys.argv[1], sys.stdin.read(int(sys.argv[2]))",
        "request = urllib.request.Request(url, headers={'Authorization': 'token ' + token})",
        "print(json.load(urllib.request.urlopen(request))['login'])");

    private static final Duration LOGIN_TIMEOUT = Duration.ofMinutes(1);

    private final AfonPropertyProvider properties;

    public GitSmokeMain(AfonPropertyProvider properties) {
        this.properties = properties;
    }

    /**
     * @return whether the call failed with a server error of Gitea, {@code The requested URL returned error: 5xx}, which is not the answer that the test
     * is after, and may pass when made again
     */
    static boolean isServerError(ExecResult result) {
        return !result.isSuccess() && SERVER_ERROR.matcher(result.stderr()).find();
    }

    /**
     * Makes the call, again, after a delay, for as long as Gitea answers it with a server error, up to the attempts: any other result, failed or not, is
     * the call's answer.
     */
    static ExecResult retryingServerErrors(Call call, int attempts, long delayMillis, Sleeper sleeper) throws Exception {
        ExecResult result = call.run();
        for (int attempt = 1; attempt < attempts && isServerError(result); attempt++) {
            logger.info("Gitea answered with a server error ({}), trying again in {} ms: attempt {} of {}", Credentials.redact(result.stderr()).strip(),
                        delayMillis, attempt + 1, attempts);
            sleeper.sleep(delayMillis);
            result = call.run();
        }
        return result;
    }

    private static ExecResult retrying(Call call) throws Exception {
        return retryingServerErrors(call, ATTEMPTS, DELAY_MILLIS, Thread::sleep);
    }

    private List<String> checkGit() throws Exception {
        List<String> errors = new ArrayList<>();
        try (KubeClient client = new KubeClient(properties)) {
            GiteaAccess access = GiteaAccess.of(properties);
            if (access == GiteaAccess.TOKEN) {
                errors.addAll(checkGitWithTheTokenOfTheHub(client));
            } else if (access == GiteaAccess.OIDC) {
                errors.addAll(checkGitAsMember(client));
            } else {
                JupyterHubSpawner spawner    = new JupyterHubSpawner(client);
                String            jupyterPod = spawner.spawnWithJupyterToken(properties);
                String            user       = properties.getValue(AfonProperty.USER_ID);
                String            password   = spawner.propertyOf(user, JupyterHubSpawner::toPassword);

                errors.addAll(errorsWhenRunning(jupyterPod, client, user, password, "Repository not found"));
                errors.addAll(errorsWhenRunning(jupyterPod, client, user, password + "X", "Failed to authenticate user"));
                errors.addAll(pullOrCreateTestRepo(jupyterPod, client, user, password));
            }
        }
        return errors;
    }

    /**
     * With {@link GiteaAccess#TOKEN}: the pod that the hub makes for the user has their account and token, which it is given in its environment, and git uses
     * them with no credential in the URL, for Gitea alone.
     */
    private @NonNull List<String> checkGitWithTheTokenOfTheHub(KubeClient client) throws Exception {
        String jupyterPod = UserPod.podOf(client, properties);
        String user  = client.exec(jupyterPod, "printenv", "GITEA_USER").stdout().strip();
        String token = client.exec(jupyterPod, "printenv", "GITEA_TOKEN").stdout().strip();
        if (user.isEmpty() || token.isEmpty()) {
            return List.of("The notebook pod has no GITEA_USER and GITEA_TOKEN: the hub gives them when it starts the pod, see its log for why it did not");
        }
        List<String> errors = new ArrayList<>(errorsWhenRunning(jupyterPod, client, user, token + "X", "Authentication failed"));
        // the token is of the repositories only, so it makes none through the API: the repository is made as a member makes one, by pushing to it, and
        // everything is with the credential helper that the hub sets in the pod, which gives git the token with none in the URL
        String repo = format("http://%s/%s/%s.git", GITEA, user, TEST_REPO);
        ExecResult lsRemote = retrying(() -> client.exec(jupyterPod, "git", "ls-remote", repo));
        if (!lsRemote.isSuccess() && lsRemote.stderr().contains("Repository not found")) {
            logger.info("{} does not exist for {}, so making it by pushing to it", TEST_REPO, user);
            ExecResult pushed = retrying(() -> client.exec(jupyterPod, "sh", "-c", String.join("; ",
                "set -e", "dir=$(mktemp -d)", "cd \"$dir\"", "git init -q",
                "git -c user.email=smoke@afon.invalid -c user.name=smoke commit -q --allow-empty -m smoke",
                format("git push %s HEAD:main", repo))));
            if (!pushed.isSuccess()) {
                errors.add(format("Could not make %s by pushing to it: %s", TEST_REPO, Credentials.redact(pushed.stderr())));
                return errors;
            }
        } else if (!lsRemote.isSuccess()) {
            errors.add(format("Git did not use the token of the pod's environment for %s: %s", TEST_REPO, Credentials.redact(lsRemote.stderr())));
            return errors;
        }
        boolean    cloned = client.exec(jupyterPod, "test", "-d", TEST_REPO + "/.git").isSuccess();
        ExecResult pulled = retrying(() -> cloned
            ? client.exec(jupyterPod, "git", "-C", TEST_REPO, "pull", repo)
            : client.exec(jupyterPod, "git", "clone", repo, TEST_REPO));
        if (!pulled.isSuccess()) {
            errors.add(format("Could not pull %s: %s", TEST_REPO, Credentials.redact(pulled.stderr())));
        }
        return errors;
    }

    private @NonNull List<String> checkGitAsMember(KubeClient client) throws Exception {
        // first, as it says what is missing where the project stack has no smoke member
        String jupyterPod = UserPod.podOf(client, properties);
        AfonCloud cloud  = new SmokeConfig(properties).cloud();
        String    member = properties.getValue(AfonProperty.SMOKE_MEMBER);
        SmokeMemberCredentials credentials = SmokeMemberCredentials
            .read(FileProjectStackProvider.secretsDir(ProjectStackEnv.defaultAfonHome(), properties.getValue(AfonProperty.PROJECT_ID)), member)
            .orElseThrow(() -> new IllegalStateException("No credentials for " + member + ": give them with manage-identity smoke-credentials"));
        URI    git        = URI.create("https://" + GitDomain.of(properties.getCloudValue(cloud, AfonCloudProperty.JUPYTER_DOMAIN_NAME)) + "/");
        String tokenName  = "smoke-" + System.currentTimeMillis();
        String token      = new KeyCloakMemberLogin(URI.create(properties.getOidcIssuerUrl(cloud)))
            .giteaToken(git, tokenName, member, credentials.password(), credentials.totpSecret());

        // the token is given on stdin, so that it is in no command line that is logged
        ExecResult login = client.exec("default", jupyterPod, null, LOGIN_TIMEOUT, token.getBytes(StandardCharsets.UTF_8),
                                       "python3", "-c", LOGIN_SCRIPT, format("http://%s/api/v1/user", GITEA), String.valueOf(token.length()));
        if (!login.isSuccess()) {
            return List.of("Gitea did not take the member's token: " + Credentials.redact(login.stderr()));
        }
        String user = login.stdout().strip();

        List<String> errors = new ArrayList<>(errorsWhenRunning(jupyterPod, client, user, token, "Repository not found"));
        errors.addAll(errorsWhenRunning(jupyterPod, client, user, token + "X", "Authentication failed"));
        // the member's password of the central identity, which only the sign-in takes
        errors.addAll(errorsWhenRunning(jupyterPod, client, user, URLEncoder.encode(credentials.password(), StandardCharsets.UTF_8), "Authentication failed"));
        errors.addAll(pullOrCreateTestRepo(jupyterPod, client, user, token));
        // the token is deleted, as those of a member who is removed are, so that runs leave none behind, and is then refused
        GiteaTokens.inCluster(client, properties, tokens -> tokens.delete(user, tokenName));
        errors.addAll(errorsWhenRunning(jupyterPod, client, user, token, "Authentication failed"));
        return errors;
    }

    private @NonNull List<String> errorsWhenRunning(String jupyterPod,
                                                    KubeClient client,
                                                    String user,
                                                    String password,
                                                    String expected) throws Exception {
        List<String> errors = new ArrayList<>();
        ExecResult authenticatedRead = checkGitAccessFromJupyterPod(jupyterPod, client, user, password);
        if (!authenticatedRead.stderr().contains(expected)) {
            errors.add(format("Was expecting '%s' but got '%s'", expected, authenticatedRead.stderr()));
        }
        return errors;
    }

    /**
     * Pulls {@link #TEST_REPO} into the Jupyter pod, cloning it first if it is not there yet, and creating it in Gitea
     * for the user if Gitea does not have it.
     */
    private @NonNull List<String> pullOrCreateTestRepo(String jupyterPod,
                                                       KubeClient client,
                                                       String user,
                                                       String password) throws Exception {
        List<String> errors  = new ArrayList<>();
        String       repoUrl = format("http://%s:%s@%s/%s/%s.git", user, password, GITEA, user, TEST_REPO);

        ExecResult lsRemote = retrying(() -> client.exec(jupyterPod, "git", "ls-remote", repoUrl));
        if (!lsRemote.isSuccess()) {
            if (isServerError(lsRemote)) {
                // Gitea still has the repository in its database but not on its volume, eg the volume was recreated: it answers 500, not
                // "Repository not found", for ever.  The repository only serves this test, so it is dropped, to be created again below.
                logger.warn("Gitea keeps answering with a server error for {} of {} ({}), so deleting it to create it again", TEST_REPO, user,
                            Credentials.redact(lsRemote.stderr()).strip());
                ExecResult deleted = client.exec(jupyterPod, "python3", "-c", DELETE_REPO_SCRIPT,
                                                 format("http://%s/api/v1/repos/%s/%s", GITEA, user, TEST_REPO), user, password);
                if (!deleted.isSuccess()) {
                    errors.add(format("Could not reach %s, and could not delete it: %s | %s", TEST_REPO,
                                      Credentials.redact(lsRemote.stderr()), Credentials.redact(deleted.stderr())));
                    return errors;
                }
            } else if (!lsRemote.stderr().contains("Repository not found")) {
                errors.add(format("Could not reach %s: %s", TEST_REPO, Credentials.redact(lsRemote.stderr())));
                return errors;
            }
            logger.info("{} does not exist for {}, so creating it", TEST_REPO, user);
            ExecResult created = client.exec(jupyterPod,
                                             "wget", "-qO-", "--auth-no-challenge",
                                             "--user=" + user, "--password=" + password,
                                             "--header=Content-Type: application/json",
                                             format("--post-data={\"name\":\"%s\",\"auto_init\":true}", TEST_REPO),
                                             format("http://%s/api/v1/user/repos", GITEA));
            if (!created.isSuccess()) {
                errors.add(format("Could not create %s:\nerror=%s\nstdout=%s\ncommand=%s\nhost=%s",
                                  TEST_REPO, Credentials.redact(created.stderr()), Credentials.redact(created.stdout()),
                                  Credentials.redact(created.command()), created.host()));
                return errors;
            }
        }

        boolean    cloned = client.exec(jupyterPod, "test", "-d", TEST_REPO + "/.git").isSuccess();
        ExecResult pulled = retrying(() -> cloned
            ? client.exec(jupyterPod, "git", "-C", TEST_REPO, "pull", repoUrl)
            : client.exec(jupyterPod, "git", "clone", repoUrl, TEST_REPO));
        if (!pulled.isSuccess()) {
            errors.add(format("Could not pull %s: %s", TEST_REPO, Credentials.redact(pulled.stderr())));
        }
        return errors;
    }

    private ExecResult checkGitAccessFromJupyterPod(String podName,
                                                          KubeClient client,
                                                          String user,
                                                          String password) throws Exception {

        // under the user's own name, as for an owner that Gitea does not have it answers "not found" even to a wrong password
        String commandLine = format("git ls-remote http://%s:%s@%s/%s/bogus_repository.git", user, password, GITEA, user);
        PodCommand command = new PodCommand(client,
                                            podName,
                                            commandLine);
        return command.run().get(0);
    }

}
