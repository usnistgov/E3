#!/bin/bash

VERSION=${1:?Usage: docker-push.sh <version>}

# Push image
docker push "docker.nist.gov:4567/eldst/e3/server:${VERSION}" &&
    docker push "docker.nist.gov:4567/eldst/e3/server:latest"
