# Economic Evaluation Engine - E3

![GitHub repo size](https://img.shields.io/github/repo-size/usnistgov/E3)
![GitHub contributors](https://img.shields.io/github/contributors/usnistgov/E3)
![GitHub stars](https://img.shields.io/github/stars/usnistgov/E3?style=social)
![GitHub forks](https://img.shields.io/github/forks/usnistgov/E3?style=social)

E3 is a NIST economic evaluation engine for analyzing costs, benefits, and alternative investments, including
sensitivity and uncertainty analysis. The current implementation is a Java multi-module project with a standalone
command-line interface and a Spring Boot REST API. The web application also provides an OAuth2-authenticated dashboard
for managing API tokens.

## Project structure

| Module | Purpose |
|---|---|
| `core` | Economic analysis engine and configurable analysis pipelines |
| `validation` | JSON input parsing and JSON Schema validation |
| `cli` | Standalone command-line interface built with Picocli |
| `web` | Spring Boot API, Thymeleaf dashboard, OAuth2 login, and PostgreSQL persistence |

## Getting started

### Prerequisites

- JDK 25, with `JAVA_HOME` set appropriately. All modules use a Java 25 toolchain.
- The included Gradle wrapper; a separate Gradle installation is not required.
- Docker with Docker Compose for the container setup and Testcontainers integration tests.
- PostgreSQL and Google OAuth2 client credentials to run the web application. Neither is needed for the CLI.

Clone the repository and run commands from its root:

```bash
git clone https://github.com/usnistgov/E3.git
cd E3
```

### Build and test

```bash
./gradlew build
./gradlew test
```

The build runs tests. The web module's PostgreSQL integration tests use Testcontainers and require an accessible Docker
runtime; they start their own database and do not require real OAuth credentials.

To build the executable web JAR or standalone CLI JAR without running the full test suite:

```bash
./gradlew :web:bootJar
./gradlew :cli:shadowJar
```

Artifacts are written to `web/build/libs/` and `cli/build/libs/`, respectively.

### Run the CLI

The CLI reads a JSON request file and writes JSON results to standard output by default. Replace `request.json` below
with your own E3 input file; it is not a bundled example.

```bash
./gradlew :cli:run --args='--help'
./gradlew :cli:run --args='request.json'
./gradlew :cli:run --args='request.json required,measure --output results.json'
```

The optional second positional argument is a comma-separated list of outputs, overriding `analysis.outputObjects` in
the request. `--output` (or `-o`) writes results to a file. Features can be enabled or disabled for an invocation,
overriding their environment settings:

```bash
./gradlew :cli:run --args='request.json --disable edges --enable uncertainty'
```

`--enable` and `--disable` accept `uncertainty`, `sensitivity`, or `edges` and can be repeated for different features.
Enabled analyses must still be requested in the input's output selection.

After building the standalone JAR, you can run it directly:

```bash
java -jar cli/build/libs/cli-1.0.0-all.jar request.json --output results.json
```

### Run the web application locally

1. Start the database supplied by Compose:

   ```bash
   docker compose up -d postgres
   ```

   Wait for PostgreSQL to accept connections. The local defaults in
   `web/src/main/resources/application.properties` target `jdbc:postgresql://localhost:5432/testdb` and match the
   development database in `docker-compose.yml`. These example credentials are not suitable for production.

2. Configure a Google OAuth2 client and register `http://localhost:8080/login/oauth2/code/google` as an authorized
   redirect URI. The web application loads `web/src/main/resources/oauth2.properties` and requires exactly one OAuth2
   client registration. Supply your own credentials securely using Spring environment overrides:

   - `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENTID`
   - `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENTSECRET`

   Do not commit credentials or bake real secrets into application JARs or container images.

3. Start the application:

   ```bash
   ./gradlew :web:bootRun
   ```

   Open `http://localhost:8080/`. Visit `/dashboard`, sign in through Google, and use `/token/create` to create an API
   token. Copy and securely store the full token when it is displayed; it is shown only once.

For a different database, override `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and
`SPRING_DATASOURCE_PASSWORD`. Web configuration uses Spring properties in addition to the engine settings described below.

### Call the analysis API

Submit JSON to `POST /api/v2/analysis` using the token created in the dashboard. Set `E3_API_TOKEN` in your shell to the
full token (`prefix.token`), then run:

```bash
curl --request POST http://localhost:8080/api/v2/analysis \
  --header 'Content-Type: application/json' \
  --header "Authorization: Api-Key: ${E3_API_TOKEN}" \
  --data-binary @request.json
```

The authorization value must start with `Api-Key: `, including the colon and space. Authentication does not use a
query-string key or a Bearer token.

See [api-definition.yaml](api-definition.yaml) and the [Bruno request collection](bruno/E3) for API reference material
and request examples.

### Run with Docker

The supplied `docker-compose.yml` runs the Java API on port 8080 and PostgreSQL. It references
`dockreg.el.nist.gov/e3/api:java`; there is no Compose build directive, so `docker compose build` alone does not build
the application.

Build the image locally with the provided Gradle task:

```bash
./gradlew :web:dockerBuild
```

Alternatively, pull the configured image if you have access to the NIST registry:

```bash
docker compose pull api_java
```

Compose mounts `web/src/main/resources/application.properties` and `web/src/main/resources/oauth2.properties` into
`/app`. Configure OAuth credentials as described above. Inside the API container, the database host must be `postgres`,
not `localhost`. Add the following environment settings under the existing `api_java` service in `docker-compose.yml`
(the OAuth variables must already be set securely in your shell):

```yaml
services:
  api_java:
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/testdb
      SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENTID: ${SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENTID:?Set Google client ID}
      SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENTSECRET: ${SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENTSECRET:?Set Google client secret}
```

Then start the database, wait for it to accept connections, and start the application:

```bash
docker compose up -d postgres
docker compose up -d api_java
```

The application is available at `http://localhost:8080/`. For deployment, replace the development database credentials,
supply secrets externally, and register the externally visible OAuth callback URI with Google.

## Configuration

The analysis engine's feature and uncertainty settings are read from environment variables, without an engine
configuration file. Unset or blank variables use the defaults below; values that cannot be parsed log a warning and
fall back to the default. Process-wide settings are read once on first access. The CLI also supports feature overrides
through `--enable` and `--disable`.

The web application separately uses Spring configuration files and environment overrides for database, OAuth2, and
other server settings.

### Features

Disabling a feature removes its output key entirely. A request that asks for that output then receives no value for it.
Enabling a feature makes it available; select its output in `analysis.outputObjects` to request it.

| Variable | Default | Effect |
|---|---|---|
| `E3_ENABLE_UNCERTAINTY` | `true` | Enables the `uncertainty` pipeline and the `uncertainty` input extension |
| `E3_ENABLE_SENSITIVITY` | `true` | Enables the `sensitivity` pipeline and the `sensitivityObjects` input extension |
| `E3_ENABLE_EDGES` | `true` | Enables the `edges` and `edges-baseline` pipelines |

The core analysis stages (`quantity`, `values`, `residualvalue`, `discounted`, `required`, `optional`,
`baseline-measure`, `measure`) are always enabled and are not configurable.

### Uncertainty analysis

These settings bound the convergence loop. `E3_UNCERTAINTY_TOLERANCE` is the convergence threshold for the total cost
and benefit stops. Once the minimum iteration count is reached, convergence is checked at stride multiples, up to the
maximum iteration count. The maximum is a cap, not a fixed sample count.

| Variable | Default |
|---|---|
| `E3_UNCERTAINTY_MAX_ITERATIONS` | `10000` |
| `E3_UNCERTAINTY_MIN_ITERATIONS` | `500` |
| `E3_UNCERTAINTY_STRIDE` | `100` |
| `E3_UNCERTAINTY_TOLERANCE` | `0.0001` |

To reproduce random draws for an unchanged uncertainty analysis, pass an explicit integer `seed` on each uncertainty
input object. An absent seed uses an unseeded generator and does not provide reproducibility.

### Running with different settings

Locally, set them in the shell before starting E3:

```bash
E3_ENABLE_EDGES=false E3_UNCERTAINTY_MAX_ITERATIONS=5000 ./gradlew :web:bootRun
```

With Docker Compose, add them to the existing `api_java.environment` settings:

```yaml
services:
  api_java:
    environment:
      E3_ENABLE_EDGES: "false"
      E3_UNCERTAINTY_MAX_ITERATIONS: "5000"
```