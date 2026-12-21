package health.emrys.afon.ops;

import health.emrys.afon.cdk.DockerImageDefinitions;
import health.emrys.afon.cdk.DockerImagePinner;
import health.emrys.afon.cdk.DockerImageSigner;
import health.emrys.afon.cdk.DockerImages;
import health.emrys.afon.cdk.azure.AzureCloudProvider;
import health.emrys.afon.config.AfonCloud;
import health.emrys.afon.config.AfonCloudProperty;
import health.emrys.afon.config.ConfigUtils;
import health.emrys.afon.ops.config.OpsPropertyProvider;
import health.emrys.afon.ops.reports.ChartImageReport;
import health.emrys.afon.ops.reports.DockerImageReport;
import health.emrys.afon.ops.reports.SignatureReport;
import health.emrys.afon.ops.reports.SignReport;
import health.emrys.afon.ops.synth.ChartImages;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;

/**
 * Prints the reference of a Docker image of {@code docker-images.yaml}, for a shell script that needs one, as
 * {@code AFON_DOCKER_IMAGE=<image>:<tag>[@<digest>]}.  Usage: {@code docker-image <name>}, eg {@code docker-image postgres-alpine}.
 * {@code docker-image --export} writes the bundled images file to the config dir instead, to edit it, and
 * {@code docker-image --pin [--file <file>] [<name>...]} looks up the digests of its images in their registries and writes them to it,
 * and {@code docker-image --verify [--file <file>] [--report <file>] [<name>...]} only checks that they are those the tags point to, failing if not,
 * and {@code docker-image --verify --signatures [--cloud <cloud>] [--report <file>] [<name>...]} checks instead that they have a signature that verifies with the public key of the cloud,
 * and {@code docker-image --sign [--cloud <cloud>] [--report <file>] [<name>...]} signs them at their digests with the cosign key of the cloud, after mirroring those that are not first-party
 * to its registry, and {@code docker-image --public-key [--cloud <cloud>]} prints the public key of that key, as the property that Kyverno verifies the images with.
 */
public class DockerImageMain {

    private static final Logger logger = LoggerFactory.getLogger(DockerImageMain.class);

    /**
     * Logs a line, so that it goes to afon.log as well as the console.  Only what a script reads from the output, ie the reference of an
     * image and the public key, is printed.
     */
    private static void info(String format, Object... args) {
        logger.info(String.format(format, args).stripTrailing());
    }

    /**
     * The name of the line printed.
     */
    static final String VARIABLE = "AFON_DOCKER_IMAGE";

    static final String EXPORT_OPTION = "--export";
    static final String PIN_OPTION = "--pin";
    static final String CHARTS_OPTION = "--charts";
    static final String VERIFY_OPTION = "--verify";
    static final String SIGN_OPTION = "--sign";
    static final String PUBLIC_KEY_OPTION = "--public-key";
    static final String REPOSITORIES_OPTION = "--repositories";
    static final String SIGNATURES_OPTION = "--signatures";
    private static final String CLOUD_OPTION = "--cloud";
    private static final String FILE_OPTION = "--file";
    private static final String REPORT_OPTION = "--report";

    /**
     * @param file  the images file to pin or verify, or {@code null} for that in effect, when verifying
     * @param names the images to pin or verify, or none for those that have a digest already
     * @param report the file to write the report of {@code --verify} to, as JSON or Markdown by its extension, or {@code null} for none
     */
    record PinArguments(Path file, List<String> names, Path report) {

        /**
         * @param args      {@code --pin|--verify [--file <file>] [<name>...]}
         * @param configDir the config dir, whose images file is pinned unless one is given
         * @throws IllegalArgumentException if they are not as above, or there is no file to pin
         */
        static PinArguments of(String[] args, String configDir) {
            return of(args, configDir, true);
        }

        /**
         * @param fileRequired whether there must be a file: to pin, the one given or that of the config dir; to verify, any images in effect will do
         */
        static PinArguments of(String[] args, String configDir, boolean fileRequired) {
            Path file = null;
            Path report = null;
            List<String> names = new ArrayList<>();
            for (int i = 1; i < args.length; i++) {
                if (FILE_OPTION.equals(args[i])) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(FILE_OPTION + " requires a file");
                    }
                    file = Path.of(args[++i]);
                } else if (REPORT_OPTION.equals(args[i])) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(REPORT_OPTION + " requires a file, *.json or *.md");
                    }
                    report = Path.of(args[++i]);
                    DockerImageReport.checkWritable(report);
                } else if (args[i].startsWith("--")) {
                    throw new IllegalArgumentException("Unknown option " + args[i] + ", usage: docker-image " + PIN_OPTION + "|" + VERIFY_OPTION + " [" + FILE_OPTION + " <file>] [" + REPORT_OPTION + " <file>] [<name>...]");
                } else {
                    names.add(args[i]);
                }
            }
            if (file == null && fileRequired) {
                file = Path.of(configDir, DockerImageDefinitions.IMAGES_FILE);
                if (!java.nio.file.Files.isRegularFile(file)) {
                    throw new IllegalArgumentException(String.format(
                        "No %s to pin: export the bundled one to the config dir with docker-image %s, or give the file with %s",
                        file, EXPORT_OPTION, FILE_OPTION));
                }
            }
            return new PinArguments(file, names, report);
        }
    }

    /**
     * @param cloud the cloud whose registry and key to use
     * @param report the file to write the record of {@code --sign} to, as JSON or Markdown by its extension, or {@code null} for none
     * @param names the images to sign, or none for those that have a digest
     */
    record SignArguments(AfonCloud cloud, List<String> names, Path report) {

        /**
         * @param args       {@code --sign [--cloud <cloud>] [--report <file>] [<name>...]}, or {@code --public-key [--cloud <cloud>]}
         * @param defaultCloud the cloud to use when none is given, eg that of {@code AFON_CLOUD}, blank or {@code ALL} for none
         * @throws IllegalArgumentException if they are not as above, or there is no single cloud
         */
        static SignArguments of(String[] args, String defaultCloud) {
            return of(args, defaultCloud, true);
        }

        /**
         * @param names whether names of images are accepted
         */
        static SignArguments of(String[] args, String defaultCloud, boolean names) {
            String cloud = defaultCloud;
            List<String> images = new ArrayList<>();
            Path report = null;
            for (int i = 1; i < args.length; i++) {
                if (CLOUD_OPTION.equals(args[i])) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(CLOUD_OPTION + " requires a cloud, one of aws, azure or gcp");
                    }
                    cloud = args[++i];
                } else if (REPORT_OPTION.equals(args[i]) && names) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(REPORT_OPTION + " requires a file, *.json or *.md");
                    }
                    report = Path.of(args[++i]);
                    DockerImageReport.checkWritable(report);
                } else if (args[i].startsWith("--")) {
                    throw new IllegalArgumentException("Unknown option " + args[i] + ", usage: docker-image " + args[0] + " [" + CLOUD_OPTION + " <cloud>]" + (names ? " [" + REPORT_OPTION + " <file>] [<name>...]" : ""));
                } else if (!names) {
                    throw new IllegalArgumentException(args[0] + " takes no image names, only " + CLOUD_OPTION + " <cloud>");
                } else {
                    images.add(args[i]);
                }
            }
            if (cloud == null || cloud.isBlank() || ConfigUtils.CLOUD_ALL.equalsIgnoreCase(cloud)) {
                throw new IllegalArgumentException("Signing needs one cloud, whose registry and key to use: give " + CLOUD_OPTION + " <aws|azure|gcp>, or set " + ConfigUtils.AFON_CLOUD_ENV);
            }
            try {
                return new SignArguments(AfonCloud.valueOf(cloud.toUpperCase(java.util.Locale.ROOT)), images, report);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown cloud '" + cloud + "', expected one of aws, azure or gcp");
            }
        }
    }

    /**
     * Prints the repositories of the registry that the images are copied to, one per line, as the registry names them, ie the repository of
     * each mirrored image without the host of the registry, eg {@code emrys/keycloak/keycloak}, for what has to make them first, as ECR does.
     */
    private static void repositories(SignArguments arguments) {
        String registry = new OpsPropertyProvider().getCloudValue(arguments.cloud(), AfonCloudProperty.IMAGE_REGISTRY, "");
        if (registry.isBlank()) {
            throw new IllegalArgumentException(String.format("Set %s to list the repositories of its images",
                AfonCloudProperty.IMAGE_REGISTRY.forCloud(arguments.cloud()).orElseThrow()));
        }
        // read by the scripts, so printed, not logged
        repositoryNames(DockerImages.all(), registry).forEach(System.out::println);
    }

    /**
     * @return the repositories that the mirrored images are copied to, without the host of the registry, in the order of the file, each once
     */
    static List<String> repositoryNames(java.util.Map<String, DockerImageDefinitions.Definition> images, String registry) {
        String host = registry.strip().split("/", 2)[0];
        return images.values().stream().filter(image -> image.isMirrored(registry))
                     .map(image -> image.repository(registry).substring(host.length() + 1)).distinct().toList();
    }

    private static void publicKey(SignArguments arguments) {
        var properties = new OpsPropertyProvider();
        String key = properties.getCloudValue(arguments.cloud(), AfonCloudProperty.COSIGN_KEY, "");
        if (key.isBlank()) {
            throw new IllegalArgumentException(String.format("Set %s to export its public key",
                AfonCloudProperty.COSIGN_KEY.forCloud(arguments.cloud()).orElseThrow()));
        }
        try {
            // not logged: it is the line to put in the config, which the scripts read from the output
            System.out.printf("%s=%s%n", AfonCloudProperty.COSIGN_PUBLIC_KEY.forCloud(arguments.cloud()).orElseThrow(),
                              DockerImageSigner.publicKey(key, DockerImageSigner.outputs()));
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /**
     * @return whether every image checked has a signature that verifies with the public key of the cloud
     */
    private static boolean verifySignatures(SignArguments arguments) {
        var properties = new OpsPropertyProvider();
        String registry = properties.getCloudValue(arguments.cloud(), AfonCloudProperty.IMAGE_REGISTRY, "");
        String publicKey = properties.getCloudValue(arguments.cloud(), AfonCloudProperty.COSIGN_PUBLIC_KEY, "");
        if (registry.isBlank() || publicKey.isBlank()) {
            throw new IllegalArgumentException(String.format("Set %s and %s to verify the signatures of the images for %s",
                AfonCloudProperty.IMAGE_REGISTRY.forCloud(arguments.cloud()).orElseThrow(),
                AfonCloudProperty.COSIGN_PUBLIC_KEY.forCloud(arguments.cloud()).orElseThrow(), arguments.cloud()));
        }
        loginToRegistry(registry);
        List<DockerImageSigner.Verified> checks;
        try {
            checks = DockerImageSigner.verify(DockerImages.all(), arguments.names(), registry, publicKey, DockerImageSigner.processes());
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        checks.forEach(check -> info("%-18s %s: %s%n", check.name(), check.image(),
                                                  check.isOk() ? "OK" : "FAILED, " + check.error()));
        long failed = checks.stream().filter(check -> !check.isOk()).count();
        info("Verified the signatures of %d images, %d failed%n", checks.size(), failed);
        reportFailedSignatures(checks, arguments.cloud());
        if (arguments.report() != null) {
            new SignatureReport(arguments.cloud().toString(), registry, java.time.Instant.now(), checks).write(arguments.report());
            info("Report written to %s%n", arguments.report());
        }
        return failed == 0;
    }

    /**
     * Says which images failed to verify, if any, and how to sign them.  It is printed as well as logged, as the console logging may be off, eg by
     * default in the CLI, which would leave a failed check looking like a passed one.
     */
    static void reportFailedSignatures(List<DockerImageSigner.Verified> checks, AfonCloud cloud) {
        List<String> failed = checks.stream().filter(check -> !check.isOk()).map(DockerImageSigner.Verified::name).toList();
        if (failed.isEmpty()) {
            return;
        }
        String failure = String.format("The signatures of %d images failed to verify: %s.  Sign them with docker-image %s --cloud %s", failed.size(),
            String.join(", ", failed), SIGN_OPTION, cloud.toString().toLowerCase(java.util.Locale.ROOT));
        logger.error(failure);
        System.err.println("Error: " + failure);
    }

    private static void sign(SignArguments arguments) {
        var properties = new OpsPropertyProvider();
        String registry = properties.getCloudValue(arguments.cloud(), AfonCloudProperty.IMAGE_REGISTRY, "");
        String key = properties.getCloudValue(arguments.cloud(), AfonCloudProperty.COSIGN_KEY, "");
        if (registry.isBlank() || key.isBlank()) {
            throw new IllegalArgumentException(String.format("Set %s and %s to sign the images for %s",
                AfonCloudProperty.IMAGE_REGISTRY.forCloud(arguments.cloud()).orElseThrow(),
                AfonCloudProperty.COSIGN_KEY.forCloud(arguments.cloud()).orElseThrow(), arguments.cloud()));
        }
        loginToRegistry(registry);
        List<DockerImageSigner.Signed> signed = new ArrayList<>();
        String error = null;
        try {
            int total = arguments.names().isEmpty()
                ? (int) DockerImages.all().values().stream().filter(image -> image.digest() != null).count()
                : arguments.names().size();
            DockerImageSigner.SignatureCheck check;
            try {
                check = DockerImageSigner.verifiesWith(key, DockerImageSigner.outputs());
            } catch (IllegalArgumentException e) {
                // an IOException is not caught: a key whose public key cannot be had, eg as access to it is refused, cannot sign either
                logger.warn("Cannot read the public key of {} to skip the images that are signed already, signing them all: {}", key, e.getMessage());
                check = reference -> false;
            }
            DockerImageSigner.sign(DockerImages.all(), arguments.names(), registry, key, progress(DockerImageSigner.processes(), total, signed::size),
                                   DockerImagePinner.docker(), signed::add, check);
        } catch (IOException | IllegalStateException e) {
            error = e.getMessage();
        }
        signed.forEach(image -> info("%-18s %s%s%n", image.name(), image.signed(),
                                                  image.mirrored() ? "  [mirrored from " + image.source() + "]" : ""));
        if (error == null) {
            info("Signed %d images with %s%n", signed.size(), key);
        } else {
            logger.error("Signing FAILED, only {} images signed with {}", signed.size(), key);
        }
        if (arguments.report() != null) {
            // written even when signing failed, to record what was signed before
            new SignReport(arguments.cloud().toString(), registry, key, java.time.Instant.now(), signed, error).write(arguments.report());
            info("Record written to %s%n", arguments.report());
        }
        if (error != null) {
            throw new IllegalStateException(error);
        }
    }

    /**
     * @return the command that logs Docker, and so cosign and oras, in to the registry with the login of the cloud, if it is an ACR, ie
     * {@code az acr login}, else empty: the login of any other registry is the user's, as it is with the credentials of the registry
     */
    static Optional<List<String>> loginCommand(String registry) {
        String acr = AzureCloudProvider.registryName(registry);
        return acr.isEmpty() ? Optional.empty() : Optional.of(List.of("az", "acr", "login", "--name", acr));
    }

    private static final java.util.regex.Pattern ECR = java.util.regex.Pattern.compile("^([0-9]{12}\\.dkr\\.ecr\\.([a-z0-9-]+)\\.amazonaws\\.com)(/.*)?$");

    /**
     * @return the host and the region of the registry if it is an ECR, ie {@code <account>.dkr.ecr.<region>.amazonaws.com[/<path>]}, else empty
     */
    static Optional<List<String>> ecr(String registry) {
        var matcher = ECR.matcher(registry == null ? "" : registry.strip());
        return matcher.matches() ? Optional.of(List.of(matcher.group(1), matcher.group(2))) : Optional.empty();
    }

    private static final java.util.regex.Pattern ARTIFACT_REGISTRY = java.util.regex.Pattern.compile("^([a-z0-9-]+-docker\\.pkg\\.dev)(/.*)?$");

    /**
     * @return the host of the registry if it is an Artifact Registry, ie {@code <location>-docker.pkg.dev/<project>/<repository>[/<path>]}, else empty
     */
    static Optional<String> artifactRegistry(String registry) {
        var matcher = ARTIFACT_REGISTRY.matcher(registry == null ? "" : registry.strip());
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /**
     * Logs in to the registry if it is an ACR, with {@code az acr login}, an ECR, with the token of {@code aws ecr get-login-password}, or an Artifact
     * Registry, with the access token of {@code gcloud auth print-access-token}, so that the
     * images can be copied to it and signed.  A failure is only reported, as the registry may already be logged in to, eg with a docker login of a
     * service principal, and a login that is really missing fails the copy with its own error.
     */
    private static void loginToRegistry(String registry) {
        try {
            var acr = loginCommand(registry);
            if (acr.isPresent()) {
                info("Logging in to the registry with: %s%n", String.join(" ", acr.get()));
                DockerImageSigner.processes().run(acr.get());
                return;
            }
            var ecr = ecr(registry);
            if (ecr.isPresent()) {
                String host = ecr.get().get(0);
                info("Logging in to the registry %s with the token of aws ecr get-login-password%n", host);
                String token = DockerImageSigner.outputs().output(List.of("aws", "ecr", "get-login-password", "--region", ecr.get().get(1)));
                DockerImageSigner.dockerLogin(host, "AWS", token);
                return;
            }
            var gar = artifactRegistry(registry);
            if (gar.isPresent()) {
                info("Logging in to the registry %s with the token of gcloud auth print-access-token%n", gar.get());
                String token = DockerImageSigner.outputs().output(List.of("gcloud", "auth", "print-access-token"));
                DockerImageSigner.dockerLogin(gar.get(), "oauth2accesstoken", token);
            }
        } catch (IOException e) {
            info("Could not log in, going on as the registry may be logged in to already: %s%n", e.getMessage());
        }
    }

    /**
     * @param done how many images are signed so far, so that the image being worked on is the next
     * @return the runner, which says what it is doing before each command, and how long it took after, as copying an image can take minutes
     */
    static DockerImageSigner.CommandRunner progress(DockerImageSigner.CommandRunner runner, int total, IntSupplier done) {
        return command -> {
            boolean sign = "cosign".equals(command.get(0));
            String image = command.get(command.size() - 1);
            int number = done.getAsInt() + 1;
            info("[%d/%d] %s %s%n", number, total, sign ? "Signing" : "Copying", image);
            long start = System.nanoTime();
            runner.run(command);
            info("[%d/%d] %s in %ds%n", number, total, sign ? "Signed" : "Copied", (System.nanoTime() - start) / 1_000_000_000L);
        };
    }

    /**
     * @return the line to print
     * @throws IllegalArgumentException if the args are not as above, or the image is not one of the images file
     */
    static List<String> lines(String[] args) {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: docker-image <name|" + EXPORT_OPTION + "|" + PIN_OPTION + "|" + VERIFY_OPTION + "|" + SIGN_OPTION + "|" + PUBLIC_KEY_OPTION + "|" + REPOSITORIES_OPTION + "|" + CHARTS_OPTION + " ...>, one of " + DockerImages.all().keySet());
        }
        var image = DockerImages.all().get(args[0]);
        if (image == null) {
            throw new IllegalArgumentException("Unknown image '" + args[0] + "', expected one of " + DockerImages.all().keySet());
        }
        return List.of(VARIABLE + "=" + image.reference());
    }

    /**
     * Reports the images that the Helm charts of the stacks pull, from the plans that were synthesised for them.
     *
     * @return whether every release could be rendered
     */
    private static boolean charts(PinArguments arguments) {
        try {
            Process helm = new ProcessBuilder("helm", "version", "--short").redirectErrorStream(true).start();
            helm.getInputStream().readAllBytes();
            if (helm.waitFor() != 0) {
                throw new IllegalStateException("helm does not run: it renders the charts");
            }
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException("helm is required to render the charts, and is not installed");
        }
        Path stacksDir = Path.of(ConfigUtils.stacksDir());
        List<String> stacks = arguments.names();
        if (stacks.isEmpty()) {
            try (var dirs = java.nio.file.Files.list(stacksDir)) {
                stacks = dirs.filter(dir -> java.nio.file.Files.isRegularFile(dir.resolve("cdk.tf.json")))
                    .map(dir -> dir.getFileName().toString()).sorted().toList();
            } catch (IOException e) {
                stacks = List.of();
            }
        }
        if (stacks.isEmpty()) {
            throw new IllegalArgumentException("No stack is synthesised in " + stacksDir + ": synthesise the stacks first, eg with validate-stack <stack-id>");
        }
        List<ChartImages.Release> releases = new ArrayList<>();
        for (String stack : stacks) {
            try {
                releases.addAll(ChartImages.inspect(stack, stacksDir.resolve(stack), ChartImages.helm()));
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }
        var report = new ChartImageReport(stacks, releases, ChartImages.listedBy(DockerImages.all()), java.time.Instant.now());
        String current = null;
        for (ChartImages.Release release : releases) {
            if (!release.stack().equals(current)) {
                current = release.stack();
                info("== %s%n", current);
            }
            info("%s (%s)%n", release.release(), release.chart());
            if (release.error() != null) {
                info("    ERROR %s%n", release.error());
            }
            release.images().stream().filter(found -> !found.test()).forEach(found -> info("    %s  %s%s%n", found.image(),
                found.isPinned() ? "pinned" : found.tag() == null ? "NO TAG" : "latest".equals(found.tag()) ? "LATEST" : "tag only",
                report.entries(false).stream().filter(entry -> entry.image().equals(found.image()) && entry.listedAs() != null).findFirst()
                    .map(entry -> "  [in docker-images.yaml: " + entry.listedAs() + "]").orElse("")));
        }
        var entries = report.entries(false);
        long tests = report.entries(true).size() - entries.size();
        info("%d images in %d releases of %d stacks, %d pinned by digest, %d only in helm test pods, %d releases not rendered%n",
                          entries.size(), releases.size(), stacks.size(), entries.stream().filter(ChartImageReport.Entry::pinned).count(), tests,
                          report.failed());
        if (arguments.report() != null) {
            report.write(arguments.report());
            info("Report written to %s%n", arguments.report());
        }
        return report.failed() == 0;
    }

    private static void pin(PinArguments arguments) {
        if (arguments.report() != null) {
            throw new IllegalArgumentException(REPORT_OPTION + " is for " + VERIFY_OPTION + ", not " + PIN_OPTION);
        }
        var changes = DockerImagePinner.pin(arguments.file(), arguments.names(), DockerImagePinner.docker(), DockerImages::version);
        changes.forEach(change -> info("%-18s %s: %s%n", change.name(), change.reference(),
                                                    !change.isChanged() ? "digest unchanged" : change.before() == null
                                                        ? "pinned to " + change.after()
                                                        : change.before() + " -> " + change.after()));
        long changed = changes.stream().filter(DockerImagePinner.Change::isChanged).count();
        info("Pinned %d images in %s, %d changed%n", changes.size(), arguments.file(), changed);
    }

    /**
     * @return whether each image checked has the digest its tag points to now
     */
    private static boolean verify(PinArguments arguments) {
        var images = arguments.file() == null ? DockerImages.all()
            : DockerImageDefinitions.load(arguments.file(), DockerImages::version);
        var checks = DockerImagePinner.verify(images, arguments.names(), DockerImagePinner.docker());
        checks.forEach(check -> info("%-18s %s: %s%n", check.name(), check.reference(),
                                                  check.isOk() ? "OK"
                                                      : check.error() != null ? "ERROR " + check.error()
                                                      : check.pinned() == null ? "UNPINNED, the tag points to " + check.registry()
                                                      : "MISMATCH, the file has " + check.pinned() + " but the tag points to " + check.registry()));
        long failed = checks.stream().filter(check -> !check.isOk()).count();
        var unpinned = arguments.names().isEmpty() ? images.values().stream().filter(image -> image.digest() == null).toList()
            : List.<DockerImageDefinitions.Definition>of();
        info("Verified %d images, %d failed%s%n", checks.size(), failed,
                          unpinned.isEmpty() ? "" : ", " + unpinned.size() + " unpinned and not checked:");
        unpinned.forEach(image -> info("  %-18s %s%n", image.name(),
                                                    image.unpinned() != null ? image.unpinned() : "no digest in the file"));
        if (failed > 0) {
            info("Update the digests with docker-image %s%n", PIN_OPTION);
        }
        if (arguments.report() != null) {
            new DockerImageReport(arguments.file() == null ? "the images in effect" : arguments.file().toString(), java.time.Instant.now(),
                                  checks.stream().map(DockerImageReport.Entry::of).toList(),
                                  unpinned.stream().map(DockerImageReport.Unpinned::of).toList()).write(arguments.report());
            info("Report written to %s%n", arguments.report());
        }
        return failed == 0;
    }

    public static void main(String[] args) {
        try {
            if (args.length == 1 && EXPORT_OPTION.equals(args[0])) {
                Path file = DockerImageDefinitions.exportBundled(Path.of(ConfigUtils.configDir()));
                info("Exported the bundled Docker images to %s, which now replaces them: edit it to define the images differently%n", file);
                return;
            }
            if (args.length >= 1 && VERIFY_OPTION.equals(args[0]) && List.of(args).contains(SIGNATURES_OPTION)) {
                String[] rest = java.util.Arrays.stream(args).filter(arg -> !SIGNATURES_OPTION.equals(arg)).toArray(String[]::new);
                System.exit(verifySignatures(SignArguments.of(rest, ConfigUtils.afonCloud())) ? 0 : 1);
                return;
            }
            if (args.length >= 1 && VERIFY_OPTION.equals(args[0])) {
                System.exit(verify(PinArguments.of(args, ConfigUtils.configDir(), false)) ? 0 : 1);
                return;
            }
            if (args.length >= 1 && SIGN_OPTION.equals(args[0])) {
                sign(SignArguments.of(args, ConfigUtils.afonCloud()));
                return;
            }
            if (args.length >= 1 && REPOSITORIES_OPTION.equals(args[0])) {
                repositories(SignArguments.of(args, ConfigUtils.afonCloud(), false));
                return;
            }
            if (args.length >= 1 && PUBLIC_KEY_OPTION.equals(args[0])) {
                publicKey(SignArguments.of(args, ConfigUtils.afonCloud(), false));
                return;
            }
            if (args.length >= 1 && CHARTS_OPTION.equals(args[0])) {
                System.exit(charts(PinArguments.of(args, ConfigUtils.configDir(), false)) ? 0 : 1);
                return;
            }
            if (args.length >= 1 && PIN_OPTION.equals(args[0])) {
                pin(PinArguments.of(args, ConfigUtils.configDir()));
                return;
            }
            lines(args).forEach(System.out::println);
        } catch (IllegalArgumentException | IllegalStateException | ExceptionInInitializerError e) {
            logger.error(e.getMessage() != null ? e.getMessage() : String.valueOf(e.getCause()));
            System.exit(1);
        }
    }
}
