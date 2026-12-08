# syntax=docker/dockerfile:1
# LoserGrid API + Admin Portal. Build from the repo root:
#   docker build -f docker/Dockerfile -t losergrid-api .

# ---- build: JDK 25 + Node 24 (Quinoa builds the portal) ----
FROM eclipse-temurin:25-jdk AS build
COPY --from=node:24-slim /usr/local/bin/node /usr/local/bin/node
COPY --from=node:24-slim /usr/local/lib/node_modules /usr/local/lib/node_modules
RUN ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s ../lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx
WORKDIR /build
COPY . .
RUN --mount=type=cache,target=/root/.m2 --mount=type=cache,target=/root/.npm \
    ./mvnw -B -pl losergrid-api -am package -DskipTests

# ---- runtime ----
FROM eclipse-temurin:25-jre
RUN groupadd --system --gid 10001 losergrid \
 && useradd --system --uid 10001 --gid losergrid --home-dir /app losergrid
WORKDIR /app
COPY --from=build --chown=losergrid:losergrid /build/losergrid-api/target/quarkus-app/ ./
USER losergrid
EXPOSE 8080
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/quarkus-run.jar"]
