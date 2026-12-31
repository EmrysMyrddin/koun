#!/bin/sh
# Generates the API client from server/openapi.json into Sources/KounCore/Generated, or into the
# directory given. Run it after a change to the schema, and commit the result.
set -eu
here=$(cd "$(dirname "$0")" && pwd)

swift run --quiet --package-path "$here/Generator" --scratch-path "$here/.build/generator" \
    swift-openapi-generator generate "$here/../../server/openapi.json" \
    --config "$here/openapi-generator-config.yaml" --output-directory "${1:-$here/Sources/KounCore/Generated}"
