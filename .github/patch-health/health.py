"""APK compatibility checks. Never emit APK contents or raw subprocess output."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import zipfile

REPO = "Rov3r/apk-test-fixtures"
TAG = "vsco"
PACKAGE = "com.vsco.cam"
PATCH = "Download posts"
CLI_REPO = "MorpheApp/morphe-desktop"
CLI_TAG = "v2.9.0"
CLI_ASSET = "morphe-desktop-2.9.0-all.jar"
CLI_COMMIT = "5a8a8488045758381a1278afdb2cdc5e8c1a1eeb"
FILENAME = re.compile(r"vsco-([0-9]{1,9}(?:\.[0-9]{1,9}){0,3})\.apk")
HEX = re.compile(r"[0-9a-f]{64}")
ROOT = Path(__file__).resolve().parents[2]
CONSTANTS = ROOT / "patches/src/main/kotlin/com/rov3r/patches/vsco/Constants.kt"


class Blocked(Exception):
    """Known setup or infrastructure problem; not a patch bug."""


def run(args, timeout=120, cwd=None):
    try:
        result = subprocess.run(args, cwd=cwd, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True,
                                errors="replace", timeout=timeout, check=False)
        return result.returncode, result.stdout
    except (OSError, subprocess.TimeoutExpired):
        return 125, ""


def require(args, timeout=120, cwd=None):
    code, output = run(args, timeout, cwd)
    if code:
        raise Blocked("Command failed; inspect the setup locally.")
    return output


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def pin(value, label):
    value = value.replace(":", "").lower().strip()
    if not HEX.fullmatch(value):
        raise Blocked(f"Configure {label} with a verified SHA-256 value.")
    return value


def versions():
    found = re.findall(r'AppTarget\(\s*version\s*=\s*"([0-9.]+)"', CONSTANTS.read_text())
    if not found or any(not FILENAME.fullmatch(f"vsco-{v}.apk") for v in found):
        raise Blocked("Could not read the declared target versions.")
    return set(found)


def select_assets(assets, supported):
    matched = {}
    for asset in assets:
        name = asset.get("name", "")
        match = FILENAME.fullmatch(name)
        if match and asset.get("state") == "uploaded":
            version = match[1]
            if version in matched:
                raise Blocked("Duplicate version in fixture release.")
            matched[version] = asset
    if not matched:
        raise Blocked("No numbered VSCO APK fixtures are available.")
    latest = max(matched, key=lambda v: tuple(map(int, v.split("."))))
    # Test every declared version plus the newest uploaded candidate.
    return [(v, matched[v]) for v in sorted(supported | {latest},
            key=lambda v: tuple(map(int, v.split(".")))) if v in matched]


def download_asset(repo, asset, file, expected=None):
    asset_id = asset.get("id")
    digest = asset.get("digest", "")
    size = asset.get("size")
    if (type(asset_id) is not int or type(size) is not int or
            not 0 < size <= 1024**3 or not isinstance(digest, str) or
            not digest.startswith("sha256:") or not HEX.fullmatch(digest[7:])):
        raise Blocked("Asset metadata lacks a valid size or SHA-256 digest.")
    if expected is not None and digest[7:] != expected:
        raise Blocked("Morphe CLI digest differs from the reviewed pin.")
    # gh follows GitHub's release asset redirects; credentials are not logged.
    with file.open("xb") as stream:
        try:
            result = subprocess.run(["gh", "api", "-H",
                                     "Accept: application/octet-stream",
                                     f"repos/{repo}/releases/assets/{asset_id}"],
                                    stdout=stream, stderr=subprocess.DEVNULL,
                                    timeout=300, check=False)
        except (OSError, subprocess.TimeoutExpired):
            raise Blocked("Asset download did not complete.") from None
    if result.returncode or file.stat().st_size != size or sha256(file) != digest[7:]:
        file.unlink(missing_ok=True)
        raise Blocked("Asset download failed integrity verification.")
    return digest[7:]


def get_cli(work):
    expected = pin(os.environ.get("MORPHE_CLI_SHA256", ""), "MORPHE_CLI_SHA256")
    tag_sha = require(["gh", "api", f"repos/{CLI_REPO}/commits/{CLI_TAG}", "--jq", ".sha"]).strip()
    if tag_sha != CLI_COMMIT:
        raise Blocked("Morphe CLI release tag changed.")
    release = json.loads(require(["gh", "api", f"repos/{CLI_REPO}/releases/tags/{CLI_TAG}"]))
    matches = [a for a in release["assets"] if a["name"] == CLI_ASSET]
    if len(matches) != 1:
        raise Blocked("Pinned CLI asset not found.")
    download_asset(CLI_REPO, matches[0], work / "morphe.jar", expected)


def fetch(work):
    if not os.environ.get("GH_TOKEN"):
        raise Blocked("Configure the read-only APK_FIXTURES_TOKEN environment secret.")
    supported = versions()
    release = json.loads(require(["gh", "api", f"repos/{REPO}/releases/tags/{TAG}"]))
    if release.get("draft") or release.get("tag_name") != TAG:
        raise Blocked("Fixture release must be published at the vsco tag.")
    release_id = release["id"]
    # github API pagination includes all assets, not just the first page.
    assets = json.loads(require(["gh", "api", "--paginate", "--slurp",
                                 f"repos/{REPO}/releases/{release_id}/assets?per_page=100"]))
    selected = select_assets([a for page in assets for a in page], supported)
    records = []
    for version, asset in selected:
        file = work / f"vsco-{version}.apk"
        digest = download_asset(REPO, asset, file)
        records.append({"version": version, "digest": digest, "supported": version in supported})
    missing = supported - {r["version"] for r in records}
    if missing:
        raise Blocked("A declared supported version has no private fixture.")
    (work / "fixtures.json").write_text(json.dumps(records))


def apk_identity(path, version, expected_signer=None):
    badging = require(["aapt", "dump", "badging", str(path)])
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'",
                      badging, re.MULTILINE)
    if not match or match[1] != PACKAGE or match[3] != version:
        raise Blocked("APK package/version does not match the fixture.")
    if re.search(r"\bsplit='[^']+'", badging.splitlines()[0]):
        raise Blocked("A split APK requires a complete supported fixture.")
    signing = require(["apksigner", "verify", "--print-certs", str(path)])
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$",
                         signing, re.MULTILINE)
    if not signers or (expected_signer and {s.lower() for s in signers} != {expected_signer}):
        raise Blocked("APK signer does not match the independently verified certificate.")
    return match[2]


def launch(apk):
    """Install and launch on an offline disposable emulator; no logcat leaves runner."""
    run(["adb", "uninstall", PACKAGE])
    code, output = run(["adb", "install", str(apk)], 120)
    if code or "Success" not in output:
        return "install"
    try:
        # Resolve launcher using Android rather than guessing an activity name.
        code, output = run(["adb", "shell", "cmd", "package", "resolve-activity", "--brief",
                            "-a", "android.intent.action.MAIN", "-c",
                            "android.intent.category.LAUNCHER", PACKAGE])
        activity = output.strip().splitlines()[-1] if output.strip() else ""
        if code or not re.fullmatch(r"com\.vsco\.cam/[A-Za-z0-9_.$]+", activity):
            return "launch"
        code, output = run(["adb", "shell", "am", "start", "-W", "-n", activity], 60)
        if code or "Status: ok" not in output:
            return "launch"
        time.sleep(12)
        code, output = run(["adb", "shell", "pidof", PACKAGE])
        if code or not re.fullmatch(r"[0-9]+(?: [0-9]+)*", output.strip()):
            return "launch"
        return "pass"
    finally:
        run(["adb", "uninstall", PACKAGE])


def patch_once(work, record, bundle, index):
    source = work / f"vsco-{record['version']}.apk"
    output = work / f"patched-{index}.apk"
    output.unlink(missing_ok=True)
    args = ["java", "-jar", str(work / "morphe.jar"), "patch", "-p", str(bundle),
            "-o", str(output), "--exclusive", "-e", PATCH]
    if not record["supported"]:
        args.append("--force")
    args.append(str(source))
    code, log = run(args, 600, work)
    if code or not output.is_file():
        # Report only explicit named patch failure, not CLI/setup/timeouts.
        named_failure = any(PATCH.lower() in line.lower() and
                            re.search(r"\b(?:failed|failure|error|exception)\b", line, re.I)
                            for line in log.splitlines())
        return ("patch" if code not in (0, 125) and named_failure else "blocked"), None
    try:
        apk_identity(output, record["version"])
        # The extension must actually be present, not merely a signed unchanged APK.
        with zipfile.ZipFile(output) as archive:
            injected = any(b"Lcom/rov3r/extension/vsco/DownloadPostsPatch;" in archive.read(entry)
                           for entry in archive.namelist()
                           if re.fullmatch(r"classes(?:[0-9]+)?\.dex", entry))
        if not injected:
            return "blocked", None
    except (Blocked, OSError, ValueError, zipfile.BadZipFile):
        return "blocked", None
    return "pass", output


def check(work):
    signer = pin(os.environ.get("VSCO_SIGNER_SHA256", ""), "VSCO_SIGNER_SHA256")
    bundle_paths = list((ROOT / "patches/build/libs").glob("*.mpp"))
    if len(bundle_paths) != 1:
        raise Blocked("Expected exactly one built patch bundle.")
    bundle = bundle_paths[0]
    records = json.loads((work / "fixtures.json").read_text())
    emulator = os.environ.get("EMULATOR_READY") == "true"
    results = []
    for record in records:
        version = record["version"]
        result = {"version": version, "supported": record["supported"], "status": "blocked"}
        results.append(result)
        try:
            source = work / f"vsco-{version}.apk"
            if sha256(source) != record["digest"]:
                raise Blocked("Fixture changed after download.")
            apk_identity(source, version, signer)
            first, output = patch_once(work, record, bundle, 1)
            if first == "patch":
                second, _ = patch_once(work, record, bundle, 2)
                result["status"] = "patch-failed" if second == first else "blocked"
            elif first == "pass":
                result["status"] = "patch-only"
                if emulator:
                    baseline = launch(source)
                    if baseline == "pass":
                        first_launch = launch(output)
                        if first_launch == "pass":
                            result["status"] = "smoke-passed"
                        elif launch(output) == first_launch and launch(source) == "pass":
                            result["status"] = first_launch + "-failed"
        except (Blocked, OSError):
            pass
        print(f"VSCO {version}: {result['status']}")
    with open(os.environ["GITHUB_OUTPUT"], "a") as stream:
        print("results=" + json.dumps(results, separators=(",", ":")), file=stream)
    # A blocked test or partial smoke never becomes a green runtime verification.
    return 0 if all(r["status"] == "smoke-passed" for r in results) else 1


def main():
    work = Path(os.environ["RUNNER_TEMP"]) / "patch-health"
    work.mkdir(mode=0o700, exist_ok=True)
    try:
        if sys.argv[1] == "cli":
            get_cli(work)
        elif sys.argv[1] == "fetch":
            fetch(work)
        elif sys.argv[1] == "check":
            return check(work)
        else:
            raise Blocked("Unknown command.")
        return 0
    except Blocked as error:
        print(f"Patch health blocked: {error}")
        return 1
    except (OSError, ValueError, KeyError, TypeError):
        print("Patch health blocked: invalid or unavailable setup data.")
        return 1


if __name__ == "__main__":
    sys.exit(main())
