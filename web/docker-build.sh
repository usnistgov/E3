#!/bin/bash

VERSION=${1:?Usage: build-docker.sh <version>}

# Ensure we are in dependency directory
rm -rf build/dependency
mkdir -p build/dependency
cd build/dependency || exit

# Exclude plain jar.
JAR_FILE=$(find ../libs -name "*.jar" -a ! -name "*-plain.jar")

# Explode jar
jar -xf "$JAR_FILE"

# Build docker image
cd ../..
docker build --build-arg DEPENDENCY=build/dependency -t "docker.nist.gov:4567/eldst/e3/server:${VERSION}" -t "docker.nist.gov:4567/eldst/e3/server:latest" .
