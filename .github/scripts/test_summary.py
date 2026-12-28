"""Summarize Gradle's JUnit XML in a GitHub Actions job, including failed runs."""

import os
import re
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path

MODULES = {"app": "📱 Phone", "wear": "⌚ Wear OS"}
MAX_FAILURES = 10


@dataclass
class Test:
    module: str
    suite: str
    name: str
    seconds: float
    status: str
    failure: ET.Element | None


def read_tests(module):
    folder = Path(module) / "build/test-results/testDebugUnitTest"
    for path in sorted(folder.glob("TEST-*.xml")):
        for case in ET.parse(path).iterfind("testcase"):
            failure = next((child for child in case if child.tag in ("failure", "error")), None)
            status = "skipped" if case.find("skipped") is not None else "passed"
            if failure is not None:
                status = "failed"
            yield Test(module, case.attrib["classname"].rsplit(".", 1)[-1], case.attrib["name"],
                       float(case.get("time", 0)), status, failure)


def text(value, limit=180):
    # Keep a test name or assertion on one line, including in workflow commands.
    value = " ".join(value.split())
    return value if len(value) <= limit else value[:limit] + "…"


def code(value, *, cell=False):
    # Test output can contain Markdown, table delimiters and literal backticks.
    value = text(value, 350)
    if cell:
        value = value.replace("|", r"\|")
    fence = max(re.findall(r"`+", value), key=len, default="") + "`"
    return f"{fence} {value} {fence}"


def result_row(label, tests):
    if not tests:
        return f"| {label} | — | — | — | — |"
    counts = Counter(test.status for test in tests)
    seconds = sum(test.seconds for test in tests)
    return (f"| {label} | {counts['passed']} | {counts['failed']} | {counts['skipped']} "
            f"| {seconds:.3f} s |")


def failure_details(test):
    failure = test.failure
    name = text(f"{test.suite}.{test.name}")
    first_line = (failure.text or "").strip().partition("\n")[0]
    reason = text(failure.get("message") or first_line or failure.get("type") or "Test failed", 350)
    # Only annotate a frame that resolves to a test source in this module.
    frames = re.findall(r"^\s*at .+?\(([\w-]+\.(?:java|kt)):(\d+)\)", failure.text or "", re.M)
    for filename, line in frames:
        paths = list((Path(test.module) / "src/test").rglob(filename))
        if len(paths) == 1 and "GITHUB_STEP_SUMMARY" in os.environ:
            message = f"{name} — {reason}".replace("%", "%25")
            print(f"::error file={paths[0]},line={line}::{message}")
            break
    return f"- {MODULES[test.module]} · {code(name)}  \n  {code(reason)}"


def summary(results, outcome, report_url):
    tests = [test for group in results.values() for test in group]
    failures = [test for test in tests if test.failure is not None]
    missing = [MODULES[module] for module, group in results.items() if not group]
    passed = sum(test.status == "passed" for test in tests)
    skipped = sum(test.status == "skipped" for test in tests)
    if failures:
        heading = f"❌ {len(failures)} failed · {passed} passed"
    elif outcome == "failure":
        heading = "❌ Gradle failed"
    elif missing:
        heading = "⚠️ Incomplete test results"
    elif not passed:
        heading = "⚠️ No tests ran"
    else:
        heading = f"✅ {passed} tests passed"
    if skipped:
        heading += f" · {skipped} skipped"

    columns = "✅ Passed | ❌ Failed | ⏭️ Skipped | Test time |\n|:--|--:|--:|--:|--:|"
    lines = [f"## {heading}", "", f"| Module | {columns}"]
    for module, group in results.items():
        lines.append(result_row(MODULES[module], group))
    if not missing:
        lines.append(result_row("**Total**", tests))
    if missing:
        lines += ["", f"Missing results for {', '.join(missing)}. See the **Run JVM tests** log."]
    if report_url:
        lines += ["", f"[Download HTML reports]({report_url}) · Extract the ZIP and open each module’s `index.html`."]

    if failures:
        lines += ["", "### Failed tests", ""]
        lines.extend(failure_details(test) for test in failures[:MAX_FAILURES])
        if len(failures) > MAX_FAILURES:
            lines += ["", f"Showing the first {MAX_FAILURES} failures. See the test log for the rest."]

    slowest = sorted((t for t in tests if t.status != "skipped"), key=lambda t: -t.seconds)[:5]
    if slowest:
        lines += ["", "<details><summary>Slowest tests</summary>", "",
                  "| Module | Test | Time |", "|:--|:--|--:|"]
        for test in slowest:
            name = code(f"{test.suite}.{test.name}", cell=True)
            lines.append(f"| {MODULES[test.module]} | {name} | {test.seconds:.3f} s |")
        lines += ["", "</details>"]

    for module, group in results.items():
        if not group:
            continue
        suites = defaultdict(list)
        for test in group:
            suites[test.suite].append(test)
        lines += ["", f"<details><summary>{MODULES[module]} · {len(suites)} test classes</summary>",
                  "", f"| Class | {columns}"]
        lines.extend(result_row(code(suite, cell=True), cases) for suite, cases in sorted(suites.items()))
        lines += ["", "</details>"]
    return "\n".join(lines)


if __name__ == "__main__":
    results = {}
    for module, label in MODULES.items():
        try:
            results[module] = list(read_tests(module))
        except (ET.ParseError, OSError, KeyError, ValueError):
            # An interrupted Gradle run can leave a partial XML file. Keep the other module.
            print(f"::warning::Could not read all {label} test reports.")
            results[module] = []
    markdown = summary(results, os.getenv("TEST_OUTCOME"), os.getenv("REPORT_URL"))
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as output:
            print(markdown, file=output)
    else:
        print(markdown)
