# syntax=docker/dockerfile:1

# The serverhost image: Java, the docker CLI and the serverhost jar. CI builds the jar first
# (./gradlew :serverhost-runtime:validateShadowJar) and passes its version as VERSION.
#
# Servers run as containers next to this one (DEPLOYMENT_TYPE=DOCKER), so they keep running while the serverhost
# restarts or updates. That takes three things from `docker run`:
# - the host's Docker socket: -v /var/run/docker.sock:/var/run/docker.sock
# - the host's network: --network host, because the serverhost finds free ports by binding them itself
# - the serverhost directory at the same path as on the host, because the serverhost hands the host's Docker the paths
#   of server directories to mount: -v /serverhost:/serverhost (with another path, also -w <path>)
# The serverhost reads and writes its files (servers, templates, serverhost.properties) in its working directory. As
# DEPLOYMENT_TYPE is set, it doesn't write a default serverhost.properties; one that exists is still read.
#
# The serverhost runs as root unless `docker run --user` says otherwise, and starts servers as the same user, so their
# files belong to it. Another user needs the socket's group: --user <uid>:<gid> --group-add <gid of docker.sock>.

# Only the docker binary, which is static, is taken from this image.
FROM docker:29-cli AS docker-cli

FROM eclipse-temurin:21-jre-noble

ARG VERSION

COPY --from=docker-cli /usr/local/bin/docker /usr/local/bin/docker
COPY serverhost-runtime/build/libs/serverhost-runtime-${VERSION}-all.jar /opt/simplecloud/serverhost.jar

ENV DEPLOYMENT_TYPE=DOCKER
WORKDIR /serverhost

LABEL org.opencontainers.image.title="SimpleCloud Serverhost" \
      org.opencontainers.image.source="https://github.com/simplecloudapp/serverhost" \
      org.opencontainers.image.licenses="AGPL-3.0-only" \
      org.opencontainers.image.version="${VERSION}"

ENTRYPOINT ["java", "-jar", "/opt/simplecloud/serverhost.jar"]
