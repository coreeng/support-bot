## Build stage
FROM gradle:9.8.0-jdk25-noble AS build
WORKDIR /build

# hadolint ignore=DL3008
RUN apt-get update && apt-get install -y --no-install-recommends postgresql postgresql-contrib && \
    rm -rf /var/lib/apt/lists/*

RUN sed -i 's/peer/trust/' '/etc/postgresql/16/main/pg_hba.conf' && \
    sed -i 's/md5/trust/' '/etc/postgresql/16/main/pg_hba.conf'

COPY gradlew .
COPY settings.gradle.kts .
COPY gradle gradle
RUN ./gradlew --no-daemon

COPY service service
COPY config config
COPY build.gradle.kts .

ARG P2P_VERSION=dev

# hadolint ignore=DL3001
RUN service postgresql start && sleep 6 && \
    su postgres -c "psql -c \"CREATE DATABASE flywaydb;\"" && \
    su postgres -c "psql -c \"ALTER USER postgres WITH PASSWORD 'fly';\"" && \
    su postgres -c "psql -c \"GRANT ALL PRIVILEGES ON DATABASE flywaydb TO postgres;\"" && \
    ./gradlew -Ddocker=true \
        -Dsupportbot.localDb.url=jdbc:postgresql://localhost:5432/flywaydb \
        -Dsupportbot.localDb.user=postgres \
        -Dsupportbot.localDb.password=fly \
        :service:jooqCodegen :service:build -Pversion="${P2P_VERSION}" --no-daemon

## Final stage
FROM registry.access.redhat.com/ubi9/openjdk-25-runtime:1.24-6
USER 0
RUN microdnf update -y \
        glib2-2.68.4-29.el9_9.2 \
        glibc-2.34-290.el9_9.2 \
        glibc-common-2.34-290.el9_9.2 \
        glibc-minimal-langpack-2.34-290.el9_9.2 \
        libzstd-1.5.5-1.el9_9.1 \
        openssl-libs-3.5.10-1.el9_9 \
        python3-3.9.25-17.el9_9.1 \
        python3-libs-3.9.25-17.el9_9.1 \
        rpm-4.16.1.3-45.el9_9 \
        rpm-libs-4.16.1.3-45.el9_9 \
    && microdnf clean all
USER 185
ARG P2P_VERSION=dev
ENV SUPPORT_BOT_VERSION=${P2P_VERSION}
WORKDIR /app
COPY --from=build /build/service/build/libs/service.jar /app/service.jar

CMD ["java", "-jar", "/app/service.jar"]

EXPOSE 8080 8081
USER 185
