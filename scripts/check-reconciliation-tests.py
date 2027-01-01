"""Check the required Surefire reports after the reconciliation CI run."""
from pathlib import Path
from xml.etree import ElementTree

reports = Path(__file__).resolve().parents[1] / "reconciliation-service/target/surefire-reports"
required = {
    "ReconciliationPostgresTests": {
        "signedFileToResolvedDiscrepancyPreservesReportAndReplay",
        "lateReportFailureRollsBackClassificationAndAllowsCleanRetry",
        "resolutionRollsBackAndConcurrentReplaysWriteOnlyOneProof",
        "engineFailureLeavesAnExplicitFailedExecution",
    },
    "ReconciliationApplicationTests": set(),
    "reconciliation.service.ReconciliationMatcherTests": set(),
    "reconciliation.service.OperationComparisonTests": set(),
    "integration.client.IssuerLedgerClientTests": set(),
    "report.ReportResponseTests": set(),
    "discrepancy.DiscrepancyMapperTests": set(),
}

for suite, scenarios in required.items():
    report = reports / f"TEST-ma.cartati.reconciliation.{suite}.xml"
    if not report.is_file():
        raise SystemExit(f"Rapport absent pour {suite}")
    root = ElementTree.parse(report).getroot()
    if not int(root.attrib["tests"]) or any(int(root.attrib[k]) for k in ("failures", "errors", "skipped")):
        raise SystemExit(f"Suite vide, incomplète ou en échec — {suite}")
    missing = scenarios - {case.attrib["name"] for case in root.findall("testcase")}
    if missing:
        raise SystemExit(f"Scénarios absents de {suite} — {sorted(missing)}")
    print(f"{suite} — {root.attrib['tests']} tests réussis")
