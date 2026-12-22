#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
classes=$(mktemp -d)
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -d "$classes" \
    src/{Probe,VirtualAdapter,Simulation}.java test/*.java
java -ea -cp "$classes" app.asx.adaptercheck.ProbeTest
java -cp "$classes" app.asx.adaptercheck.GenerateDemo ../planner/index.html "$@"
