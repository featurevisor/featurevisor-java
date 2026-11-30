#!/usr/bin/env bash
set -euo pipefail

tag="${1:?Pass a release tag}"
if [[ ! "$tag" =~ ^v5\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]]; then
  echo "Expected a Featurevisor Java v5 semantic version tag" >&2
  exit 1
fi
version="${tag#v}"
if ! grep -Fq "<revision>$version</revision>" pom.xml; then
  echo "Tag $tag does not match the Maven revision" >&2
  exit 1
fi
# Every <version> of a com.featurevisor artifact in the README's installation snippets must match the tag,
# and each published artifact must have at least one.
readme_versions="$(awk '
  /<dependency>/ { group = ""; artifact = "" }
  /<groupId>/ { group = $0; sub(/.*<groupId>/, "", group); sub(/<\/groupId>.*/, "", group) }
  /<artifactId>/ { artifact = $0; sub(/.*<artifactId>/, "", artifact); sub(/<\/artifactId>.*/, "", artifact) }
  /<version>/ && group == "com.featurevisor" {
    found = $0; sub(/.*<version>/, "", found); sub(/<\/version>.*/, "", found)
    print artifact " " found
  }
' README.md)"
for artifact in featurevisor-java featurevisor-schemas featurevisor-openfeature; do
  if ! grep -q "^$artifact " <<<"$readme_versions"; then
    echo "The README has no installation snippet for $artifact" >&2
    exit 1
  fi
done
if grep -qv " $version\$" <<<"$readme_versions"; then
  echo "Every com.featurevisor installation version in the README must match $tag" >&2
  exit 1
fi
if ! grep -Fq "version = \"$version\"" featurevisor-sdk/src/main/java/com/featurevisor/cli/CLI.java; then
  echo "CLI version does not match $tag" >&2
  exit 1
fi
echo "Validated Featurevisor Java $version"
