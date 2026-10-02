#!/bin/bash

set -euo pipefail

VERSION=${1:?Usage: docker-build.sh <version>}
JAR_FILE="build/libs/web-${VERSION}.jar"

if [[ ! -f "$JAR_FILE" ]]; then
    printf 'Missing JAR: %s. Build the matching archive with ./gradlew :web:bootJar from the repository root.\n' "$JAR_FILE" >&2
    exit 1
fi

# Ensure we are in dependency directory
rm -rf build/dependency
mkdir -p build/dependency
cd build/dependency
JAR_FILE="../libs/web-${VERSION}.jar"

# Explode jar
jar -xf "$JAR_FILE"

# Build docker image
cd ../..
docker build --build-arg DEPENDENCY=build/dependency -t "docker.nist.gov:4567/eldst/e3/server:${VERSION}" -t "docker.nist.gov:4567/eldst/e3/server:latest" .
