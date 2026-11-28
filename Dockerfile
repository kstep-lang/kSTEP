# kSTEP container images (ADR-0101, ADR-0103).
#
# Build context: the output of scripts/release/docker-context.sh (NOT the repository root). The images only
# package the already released and verified archives; nothing is compiled here.
#
#   scripts/release/docker-context.sh kstep-cli-0.5.0.zip 0.5.0 /tmp/ctx kstep-0.5.0-linux-x86-64-native.zip
#   docker buildx build --target jvm  --build-arg KSTEP_VERSION=0.5.0 -t kstep-cli:0.5.0 -f Dockerfile /tmp/ctx
#   docker buildx build --target occt --platform linux/amd64 --build-arg KSTEP_VERSION=0.5.0 -t kstep-cli:0.5.0-occt -f Dockerfile /tmp/ctx
#
# Targets:
#   jvm   (default, the LAST stage) published as :<version>: JVM-only, linux/amd64 + linux/arm64, no OCCT.
#   occt  published as :<version>-occt (ADR-0103): linux/amd64 only, Ubuntu 26.04 + the unmodified OCCT 7.9 packages of
#         the distribution (dynamically linked, LGPL-2.1 with the OCCT exception) + the native bridges. Needs the native zip
#         in the context (docker-context.sh ... <native-zip>), which also provides /usr/share/doc/kstep (source offer).
# BuildKit is required: the legacy builder would also build the occt stage.
#
# Base images are pinned by digest. Digests age (security updates) and there is no automatic bump:
# see docs/releasing.adoc, "Container image".
ARG JRE_IMAGE=eclipse-temurin:21-jre-noble@sha256:54999a956a8bf8be9af0052790a6a832bf91a62fad3199fd194c3cc28057fc62
ARG OCCT_BASE_IMAGE=ubuntu:26.04@sha256:d66b366dac61b575bee2aef07e9c26e8070096fbe84a3d4d3eb0da069b5d76db

# ---- occt: published as :<version>-occt, linux/amd64 only (ADR-0103) --------------------------------------------
FROM ${OCCT_BASE_IMAGE} AS occt
ARG KSTEP_VERSION=unknown
ARG KSTEP_REVISION=unknown
RUN [ "$(uname -m)" = x86_64 ] || { echo "target occt is linux/amd64 only" >&2; exit 1; }
# The Linux native bridge is linked against Ubuntu 26.04 (glibc/libstdc++ floor, DT_RPATH /usr/lib/x86_64-linux-gnu),
# so this base is not interchangeable with the jvm stage's base (ADR-0100 D4). The OCCT packages are the same set as
# scripts/release/deb-depends.txt (a test keeps them in sync). Nothing under /usr/share/doc or /usr/share/common-licenses
# is removed: the copyright files of the OCCT packages are part of the LGPL compliance (ADR-0103 D3).
# openjdk-21-jre-headless is a JRE, not a JDK: running kSTEP needs no compiler.
RUN timeout 900 apt-get -o Acquire::Retries=3 -o Acquire::http::Timeout=30 update \
 && timeout 900 apt-get -o Acquire::Retries=3 -o Acquire::http::Timeout=30 install -y --no-install-recommends \
      openjdk-21-jre-headless \
      libocct-foundation-7.9 libocct-modeling-data-7.9 libocct-modeling-algorithms-7.9 \
      libocct-data-exchange-7.9 libocct-ocaf-7.9 \
      libfontconfig1 libfreetype6 \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /usr/share/doc/kstep \
 && dpkg-query -W -f='${db:Status-Abbrev} ${binary:Package} ${Version} source=${source:Package} ${source:Version}\n' \
      'libocct-*' openjdk-21-jre-headless | grep '^ii ' | cut -c5- > /usr/share/doc/kstep/OCCT-PACKAGES.txt \
 && [ "$(grep -c '^libocct-' /usr/share/doc/kstep/OCCT-PACKAGES.txt)" -ge 5 ] \
 && grep -q ' source=opencascade ' /usr/share/doc/kstep/OCCT-PACKAGES.txt \
 && while read -r pkg ver rest; do \
      case "$pkg" in libocct-*) dpkg --compare-versions "$ver" ge 7.9.2+dfsg \
        || { echo "$pkg $ver is older than 7.9.2+dfsg" >&2; exit 1; } ;; esac; \
    done < /usr/share/doc/kstep/OCCT-PACKAGES.txt
COPY --chown=root:root kstep-doc/ /usr/share/doc/kstep/
RUN groupadd --system --gid 10001 kstep \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin kstep
COPY --chown=root:root kstep-native/ /opt/kstep/
RUN chmod -R go-w /opt/kstep \
 && ln -s /opt/kstep/bin/kstep /usr/local/bin/kstep \
 && mkdir /work && chown 10001:10001 /work
ENV HOME=/tmp
WORKDIR /work
USER 10001:10001
LABEL org.opencontainers.image.title="kSTEP CLI (with OCCT)" \
      org.opencontainers.image.source="https://github.com/kstep-lang/kSTEP" \
      org.opencontainers.image.url="https://kstep.dev" \
      org.opencontainers.image.licenses="Apache-2.0 AND LGPL-2.1-only WITH OCCT-exception-1.0 AND LGPL-2.0-or-later AND GPL-2.0-only WITH Classpath-exception-2.0" \
      org.opencontainers.image.base.name="ubuntu:26.04" \
      org.opencontainers.image.version="${KSTEP_VERSION}" \
      org.opencontainers.image.revision="${KSTEP_REVISION}" \
      dev.kstep.image.variant="occt" \
      org.opencontainers.image.description="kSTEP command line with OCCT 7.9 from Ubuntu (linux/amd64). Licences, source offer and exact package versions: /usr/share/doc/kstep"
ENTRYPOINT ["/opt/kstep/bin/kstep"]
CMD ["--help"]

# ---- jvm: the published image (default target, must stay the last stage) -----------------------------------------
FROM ${JRE_IMAGE} AS jvm
ARG KSTEP_VERSION=unknown
ARG KSTEP_REVISION=unknown
RUN groupadd --system --gid 10001 kstep \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin kstep
COPY --chown=root:root kstep/ /opt/kstep/
RUN chmod -R go-w /opt/kstep \
 && ln -s /opt/kstep/bin/kstep-cli /usr/local/bin/kstep \
 && mkdir /work && chown 10001:10001 /work
ENV HOME=/tmp
WORKDIR /work
USER 10001:10001
LABEL org.opencontainers.image.title="kSTEP CLI" \
      org.opencontainers.image.source="https://github.com/kstep-lang/kSTEP" \
      org.opencontainers.image.url="https://kstep.dev" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.version="${KSTEP_VERSION}" \
      org.opencontainers.image.revision="${KSTEP_REVISION}" \
      dev.kstep.image.variant="jvm" \
      org.opencontainers.image.description="kSTEP command line (JVM-only: no OCCT, geometry and constraint functions report unavailable)"
ENTRYPOINT ["/opt/kstep/bin/kstep-cli"]
CMD ["--help"]
