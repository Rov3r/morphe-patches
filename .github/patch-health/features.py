"""Run source-only Android regression probes, with bounded result reporting."""
import json
import os
from pathlib import Path
import re
import sys
import zipfile

from health import ROOT, Blocked, run

PROBE = Path(__file__).resolve().parent / "probe"
SOURCE = ROOT / "extensions/vsco/src/main/java/com/rov3r/extension/vsco"
PACKAGE = "com.rov3r.patchhealth"
COMPONENT = PACKAGE + "/com.rov3r.extension.vsco.FeatureProbe"
FEATURES = (
    "filename-template", "detail-actions", "feed-actions",
    "visibility-toggles", "link-privacy", "hls-playlist",
)
STATUSES = {"passed", "failed", "blocked"}


def command(label, args, timeout=120):
    code, output = run([str(arg) for arg in args], timeout)
    if code:
        raise Blocked(f"Feature probe setup blocked: {label}.")
    return output


def build(work):
    sdk = Path(os.environ["ANDROID_HOME"])
    tools = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    if not android.is_file():
        raise Blocked("Feature probe requires Android SDK platform 36.")
    classes = work / "classes"
    dex = work / "dex"
    classes.mkdir()
    dex.mkdir()
    sources = sorted(SOURCE.glob("*.java"))
    if not sources:
        raise Blocked("Extension sources missing.")
    command("compile Java", ["javac", "--release", "8", "-classpath", android,
                            "-d", classes, *sources, PROBE / "FeatureProbe.java"])
    jar = work / "classes.jar"
    with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as archive:
        for path in classes.rglob("*.class"):
            archive.write(path, path.relative_to(classes).as_posix())
    command("compile DEX", [tools / "d8", "--lib", android, "--min-api", "23",
                            "--output", dex, jar])
    compiled = work / "resources.zip"
    unsigned = work / "unsigned.apk"
    aligned = work / "aligned.apk"
    signed = work / "probe.apk"
    command("compile synthetic resources", [tools / "aapt2", "compile", "--dir",
                                            PROBE / "res", "-o", compiled])
    command("link test APK", [tools / "aapt2", "link", "-I", android, "--manifest",
                              PROBE / "AndroidManifest.xml", "-o", unsigned, compiled])
    with zipfile.ZipFile(unsigned, "a") as archive:
        for path in sorted(dex.glob("classes*.dex")):
            archive.write(path, path.name)
    command("align test APK", [tools / "zipalign", "-f", "4", unsigned, aligned])
    # Disposable key for this synthetic APK only; never signs the private fixture.
    key = work / "probe.jks"
    command("generate disposable test key", ["keytool", "-genkeypair", "-keystore", key,
            "-storepass", "android", "-keypass", "android", "-alias", "probe",
            "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
            "-dname", "CN=Patch Feature Probe"])
    command("sign probe", [tools / "apksigner", "sign", "--ks", key,
                            "--ks-pass", "pass:android", "--key-pass", "pass:android",
                            "--out", signed, aligned])
    command("verify probe", [tools / "apksigner", "verify", signed])
    return signed


def parse(output):
    """Accept one complete instrumentation result, not crash or partial output."""
    if re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$", output, re.M) != ["-1"]:
        raise Blocked("Probe did not finish.")
    results = {}
    for name, status in re.findall(r"^INSTRUMENTATION_RESULT: ([a-z-]+)=([a-z]+)\s*$", output, re.M):
        if name not in FEATURES or status not in STATUSES or name in results:
            raise Blocked("Invalid feature probe output.")
        results[name] = status
    if set(results) != set(FEATURES):
        raise Blocked("Incomplete feature probe output.")
    return results


def attempt():
    code, output = run(["adb", "shell", "pm", "clear", PACKAGE], 30)
    if code or output.strip() != "Success":
        raise Blocked("Could not reset synthetic test data.")
    code, output = run(["adb", "shell", "am", "instrument", "-w", "-r", COMPONENT], 90)
    if code:
        raise Blocked("Feature instrumentation unavailable.")
    return parse(output)


def combine(first, second):
    # A failed assertion must reproduce in independent clean-data runs.
    return [{"feature": name, "status": first[name] if first[name] == second[name]
             else "blocked"} for name in FEATURES]


def check(work):
    signed = build(work)
    try:
        run(["adb", "uninstall", PACKAGE], 30)
        code, output = run(["adb", "install", str(signed)], 120)
        if code or "Success" not in output:
            raise Blocked("Could not install synthetic probe.")
        return combine(attempt(), attempt())
    finally:
        run(["adb", "uninstall", PACKAGE], 30)


def main():
    results = [{"feature": name, "status": "blocked"} for name in FEATURES]
    try:
        if os.environ.get("EMULATOR_READY") != "true":
            raise Blocked("Offline emulator unavailable.")
        work = Path(os.environ["RUNNER_TEMP"]) / "patch-health" / "feature-probe"
        work.mkdir(parents=True, exist_ok=False)
        results = check(work)
    except (Blocked, OSError, ValueError, KeyError) as error:
        # Do not print arbitrary exception text; Blocked messages are fixed.
        print(str(error) if isinstance(error, Blocked) else "Feature probe setup blocked.")
    for record in results:
        print(f"VSCO source feature {record['feature']}: {record['status']}")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        output.write("results=" + json.dumps(results, separators=(",", ":")) + "\n")
    return 0 if all(item["status"] == "passed" for item in results) else 1


if __name__ == "__main__":
    sys.exit(main())
