#!/bin/bash
source ./set-env.sh || exit 1

mkdir -p ./artifacts
# Only the jar just built: a jar left by an earlier build (another version) would be provisioned too.
rm -f ./artifacts/*.jar
if [[ -e ../target ]]; then
  cp -R ../target/*-SNAPSHOT.jar ./artifacts/
fi

version=$(node -p "require('./package.json').devDependencies['@jahia/cypress']")
echo Using @jahia/cypress@$version...
npx --yes --package @jahia/cypress@$version ci.build
