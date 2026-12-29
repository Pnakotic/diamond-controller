#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf -- "$classes"' EXIT
javac --release 8 -encoding UTF-8 -d "$classes" \
    src/{Probe,VehicleCheck,Etacs,EtacsCatalog,EtacsSecurity,EtacsPresets,CodingFile,BackupLibrary,BackupDiff,DiagnosticHistory,DtcCatalog,EtacsDtc,MultiEcuScan,ObdReadiness,ObdVehicleInfo,BatteryTest,LiveSessionLog,SensorAlerts,ReadinessAssistant,AdapterProfiler,MapProjection,TileCacheCore,PdfReportWriter,InspectionReport,TripRecorder,TripReport,TripSessionHost,TripTrends,TripVaultArchive,EnhancedEngineScan,EtacsLiveData,RetainedDiagnostics,Parameter,IsoTp,StoredCodes,CustomComparison,EditorState,WriteSessionHost}.java test/*.java
java -ea -cp "$classes" app.asx.adaptercheck.ProbeTest
java -ea -cp "$classes" app.asx.adaptercheck.VehicleTest
