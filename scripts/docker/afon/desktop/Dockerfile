# check=skip=InvalidDefaultArgInFrom
# Skipped above: SPARK_VERSION has no default on purpose, so that it cannot fall behind the root pom's; build.sh passes it.
# Uses Spark 4
# Build it with: scripts/docker/afon/build.sh [--push] desktop
#FROM quay.io/jupyter/base-notebook:lab-4.1.5
# Spark is copied from the official image, built from the spark-<version>-bin-hadoop3 distribution.  Downloading the
# tarball from archive.apache.org instead took ~45 minutes in CI, as that host is throttled.
# The version of the root pom, which build.sh passes: it has no default, so that it cannot fall behind the pom's
ARG SPARK_VERSION
# The Java of the afon-base image, keep the two the same
ARG JAVA_VERSION=21
FROM apache/spark:${SPARK_VERSION} AS spark
FROM eclipse-temurin:${JAVA_VERSION}-jdk-jammy AS jdk

FROM jupyter/pyspark-notebook:x86_64-spark-3.5.0
ARG SPARK_VERSION

USER root
# 1. Install Spark (ensure correct version and Hadoop distro)
COPY --from=spark /opt/spark /opt/spark-${SPARK_VERSION}-bin-hadoop3
RUN rm -rf /usr/local/spark && rm -rf /usr/local/spark-3.5.0-bin-hadoop3
RUN ln -s /opt/spark-${SPARK_VERSION}-bin-hadoop3 /usr/local/spark

# The Temurin JDK, as in the afon-base image, in place of the Java 17 of the Jupyter base.  Linked into /usr/local/bin too, for
# the shells whose PATH does not come from the image, eg login ones.
RUN apt-get purge -y 'openjdk-17-*'
COPY --from=jdk /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH=$JAVA_HOME/bin:$PATH
RUN ln -sf $JAVA_HOME/bin/java /usr/local/bin/java

# 2. Set SPARK_HOME and PATH
#ENV SPARK_HOME=/opt/spark
#ENV PATH=$PATH:$SPARK_HOME/bin

# 3. Headless GUI stack so Apache Guacamole (deployed in-cluster) can stream
#    notebook GUIs to a web browser. Xvfb provides a virtual framebuffer,
#    fluxbox a minimal window manager, x11vnc exposes :1 over RFB on 5901.
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
        xvfb \
        x11vnc \
        fluxbox \
        xterm \
        autocutsel \
        idesk \
 && rm -rf /var/lib/apt/lists/*

# Firefox from Mozilla's official APT repo. Ubuntu's own `firefox` package on
# 22.04+ is a snap stub that won't work inside this container, so we add the
# Mozilla repo and pin it above the Ubuntu transitional package.
RUN install -d -m 0755 /etc/apt/keyrings \
 && wget -qO- https://packages.mozilla.org/apt/repo-signing-key.gpg \
        > /etc/apt/keyrings/packages.mozilla.org.asc \
 && echo "deb [signed-by=/etc/apt/keyrings/packages.mozilla.org.asc] https://packages.mozilla.org/apt mozilla main" \
        > /etc/apt/sources.list.d/mozilla.list \
 && printf 'Package: *\nPin: origin packages.mozilla.org\nPin-Priority: 1000\n' \
        > /etc/apt/preferences.d/mozilla \
 && apt-get update \
 && apt-get install -y --no-install-recommends firefox \
 && rm -rf /var/lib/apt/lists/*

# VS Code (desktop), from Microsoft's official APT repo, run in the VNC desktop like
# Firefox, so the Guacamole stream stays the only way into the pod. It is started with
# `code` from the xterm. The wrapper in /usr/local/bin (ahead of /usr/bin on PATH) passes
# --no-sandbox: Chromium's sandbox needs either the setuid chrome-sandbox, which
# KubeSpawner's allow_privilege_escalation=False (no_new_privs) defeats, or unprivileged
# user namespaces, which the container runtime's seccomp profile blocks, so without it
# the window never opens. The pod itself is the isolation boundary, one per user.
RUN wget -qO- https://packages.microsoft.com/keys/microsoft.asc \
        > /etc/apt/keyrings/packages.microsoft.asc \
 && echo "deb [arch=amd64 signed-by=/etc/apt/keyrings/packages.microsoft.asc] https://packages.microsoft.com/repos/code stable main" \
        > /etc/apt/sources.list.d/vscode.list \
 && apt-get update \
 && apt-get install -y --no-install-recommends code \
 && rm -rf /var/lib/apt/lists/* \
 && printf '#!/usr/bin/env bash\nexec /usr/bin/code --no-sandbox "$@"\n' > /usr/local/bin/code \
 && chmod +x /usr/local/bin/code

# R, from CRAN's official APT repo (Ubuntu's own is older), its signing key checked against the fingerprint CRAN publishes.
# RStudio Desktop, from Posit, which has no APT repo, so the .deb is pinned by version and checksum: when bumping
# RSTUDIO_VERSION, update RSTUDIO_SHA256 too.  Like VS Code, it runs in the VNC desktop, started with `rstudio` from the
# xterm, with --no-sandbox for the same reason, and its update check is off.  The R packages are those of r-base.
ARG RSTUDIO_VERSION=2026.11.1-204
ARG RSTUDIO_SHA256=3c90213f645359358150906b246ed50d67b0b4daf7af45608bbdb668914a1b4a
RUN apt-get update \
 && apt-get install -y --no-install-recommends gnupg \
 && wget -qO /etc/apt/keyrings/cran.asc https://cloud.r-project.org/bin/linux/ubuntu/marutter_pubkey.asc \
 && gpg --show-keys --with-colons /etc/apt/keyrings/cran.asc | grep -q '^fpr:::::::::E298A3A825C0D65DFD57CBB651716619E084DAB9:' \
 && echo "deb [signed-by=/etc/apt/keyrings/cran.asc] https://cloud.r-project.org/bin/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME")-cran40/" \
        > /etc/apt/sources.list.d/cran.list \
 && wget -qO /tmp/rstudio.deb "https://download1.rstudio.org/electron/jammy/amd64/rstudio-${RSTUDIO_VERSION}-amd64.deb" \
 && echo "${RSTUDIO_SHA256}  /tmp/rstudio.deb" | sha256sum -c - \
 && apt-get update \
 && apt-get install -y --no-install-recommends r-base /tmp/rstudio.deb \
 && rm -rf /tmp/rstudio.deb /var/lib/apt/lists/* \
 && printf '#!/usr/bin/env bash\nexec /usr/bin/rstudio --no-sandbox "$@"\n' > /usr/local/bin/rstudio \
 && chmod +x /usr/local/bin/rstudio \
 && mkdir -p /etc/rstudio \
 && printf '{\n  "check_for_updates": false\n}\n' > /etc/rstudio/rstudio-prefs.json

# Desktop shortcuts to Jupyter Lab (in Firefox), VS Code and RStudio, opened with a double click.  They are drawn by idesk,
# started by start-vnc.sh, as fluxbox has no desktop icons of its own.  $HOME is not a mounted volume, see below.
COPY --chown=${NB_UID}:${NB_GID} idesk/ /home/${NB_USER}/
# RStudio opens maximised, as its default window is taller than the screen, which hides its menu bar.
COPY --chown=${NB_UID}:${NB_GID} fluxbox/apps /home/${NB_USER}/.fluxbox/apps

# Hook scripts: jupyter docker-stacks sources every *.sh in this directory from
# start-notebook.sh (before exec'ing the main command), so DISPLAY=:1 propagates and any
# backgrounded servers start. 0-start-vnc brings up the X/VNC desktop; 1-start-local-lab
# backgrounds the loopback-only Jupyter the user works in via that desktop (localhost:8888).
COPY start-vnc.sh /usr/local/bin/before-notebook.d/0-start-vnc.sh
COPY start-local-lab.sh /usr/local/bin/before-notebook.d/1-start-local-lab.sh
RUN chmod +x /usr/local/bin/before-notebook.d/0-start-vnc.sh \
             /usr/local/bin/before-notebook.d/1-start-local-lab.sh

# 4. Install the matching PySpark package (for the Python client)
USER $NB_UID
RUN pip install --no-cache-dir pyspark==${SPARK_VERSION} grpcio\>=1.76.0 grpcio-status\>=1.76.0 zstandard\>=0.25.0

# 5. JupyterHub support. Under JupyterHub, KubeSpawner runs `jupyterhub-singleuser`
#    (not the plain notebook server) and waits for it to register back with the hub.
#    That binary ships with the `jupyterhub` package, which the base pyspark-notebook
#    image does NOT include — without it the pod starts a plain notebook that never
#    phones home, so every spawn fails with "Spawn failed: Timeout". Any 4.x
#    single-user server is wire-compatible with the 4.x hub (jupyterhub/k8s-hub:3.3.8).
#    The VNC hook in before-notebook.d still runs, since start.sh sources it before
#    exec'ing jupyterhub-singleuser. It is installed in the block below.
#
# 6. Analysis stack, pinned. The base image is Python 3.11 with a conda-built
#    numpy 1.24 ABI underneath (scipy, matplotlib, sklearn, ...), so everything
#    here must stay on numpy 1.x. That ceiling is what makes exact pins
#    necessary rather than ranges:
#      - dowhy >= 0.14 requires numpy > 2.0, so dowhy is capped at 0.13, which
#        in turn requires cvxpy < 1.5;
#      - pymc/pytensor dropped numpy 1.x after pytensor 2.27.1, which caps pymc
#        at 5.20.1;
#      - scipy/arviz/pymc releases newer than these need Python >= 3.12.
#    With open ranges pip backtracks across all of that, walks off the end of
#    the wheel-bearing releases and starts building decade-old cvxpy sdists,
#    which die with "error in cvxpy setup command: use_2to3 is invalid".
#    --only-binary=:all: is the belt-and-braces guard: fail fast instead of
#    compiling an sdist. If any of these are bumped, bump them as a set.
RUN pip install --no-cache-dir --only-binary=:all: \
    "jupyterhub==4.1.6" \
    "numpy==1.26.4" \
    "pandas==2.2.3" \
    "scipy==1.15.3" \
    "scikit-learn==1.6.1" \
    "statsmodels==0.14.4" \
    "networkx==3.4.2" \
    "numba==0.60.0" \
    "cvxpy==1.4.4" \
    "dowhy==0.13" \
    "pytensor==2.27.1" \
    "pymc==5.20.1" \
    "arviz==0.21.0" \
    "matplotlib==3.10.0" \
    "seaborn==0.13.2" \
    "pyarrow==17.0.0" \
    "trino==0.340.0" \
    "pytest==8.3.4" \
    "ruff==0.9.6"

# 7. VS Code extensions and settings, baked in at build time: the notebook pods' egress is
#    restricted to whitelisted domains (see NetworkConfig), so the Marketplace cannot be
#    reached at runtime. $HOME is not a mounted volume, so what is installed here is what
#    the user gets. ms-python.python brings its dependencies (Pylance, the debugger).
#    Telemetry and updates are off, as neither could leave the pod anyway.
RUN code --install-extension ms-python.python \
 && code --install-extension ms-toolsai.jupyter \
 && mkdir -p "${HOME}/.config/Code/User" \
 && printf '%s\n' \
      '{' \
      '  "telemetry.telemetryLevel": "off",' \
      '  "update.mode": "none",' \
      '  "extensions.autoUpdate": false,' \
      '  "extensions.autoCheckUpdates": false,' \
      '  "workbench.enableExperiments": false,' \
      '  "python.defaultInterpreterPath": "/opt/conda/bin/python"' \
      '}' > "${HOME}/.config/Code/User/settings.json"
