#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT
javac --release 8 -encoding UTF-8 -d "$classes" \
    src/{Probe,VehicleCheck,Etacs,EtacsCatalog,EtacsSecurity,EtacsPresets,CodingFile,BackupLibrary,DtcCatalog,EtacsDtc,MultiEcuScan,ObdReadiness,LiveSessionLog,RetainedDiagnostics,Parameter,IsoTp,StoredCodes,CustomComparison,EditorState,WriteSessionHost}.java test/*.java
java -ea -cp "$classes" app.asx.adaptercheck.ProbeTest
java -ea -cp "$classes" app.asx.adaptercheck.VehicleTest
