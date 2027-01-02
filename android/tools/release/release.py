"""The steps of .github/workflows/android-internal.yml that need more than a line of shell.

    check      a tag, or a rehearsal on main: may it be built, and as which version?
    sign       build the bundle with the real upload key
    rehearse   the same with a key that is made for it and thrown away
    verify     is a bundle what it should be, and signed by the expected key?
    publish    put a verified bundle on Google Play's internal testing track
    inspect    only list what Google Play has

Needs Python 3.11, Git and JDK 17 or newer. Secrets come only from the environment. The setup and
the use are in docs/ANDROID_RELEASES.md, and the tests in test_release.py beside this.
"""
import argparse
import base64
import binascii
import hashlib
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path
from xml.etree import ElementTree

import play
from play import Refused

REPOSITORY = "castab/madres-order-pad-android"
ALIAS = "madres-order-pad-upload"
ABIS = {"arm64-v8a", "x86_64"}
STATION = "libgojni.so"
TAG = re.compile(r"refs/tags/android-v((?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2})")
# A rehearsal's version, which is lower than any release's.
REHEARSAL_VERSION = "0.0.0"
MAX_VERSION_CODE = 2100000000

TOOLS = Path(__file__).resolve().parent
ANDROID = TOOLS.parents[1]
ANDROID_NAME = "{http://schemas.android.com/apk/res/android}"


def need(env, name):
    value = env.get(name, "").strip()
    if not value:
        raise Refused(f"{name} is missing. See docs/ANDROID_RELEASES.md.")
    return value


def fingerprint(text):
    """A SHA-256 as Play Console or keytool shows it, in lower case without colons."""
    value = re.sub(r"[:\s]", "", text).lower()
    if not re.fullmatch(r"[0-9a-f]{64}", value):
        raise Refused("The expected certificate fingerprint isn't a SHA-256. Copy the one of the upload key from Play Console.")
    return value


def sha256(path):
    with open(path, "rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def run(command, problem, **options):
    """Runs a tool and returns what it printed. Its errors go to the log."""
    try:
        done = subprocess.run(command, stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace", timeout=300, **options)
    except (OSError, subprocess.TimeoutExpired) as e:
        raise Refused(f"{problem} ({type(e).__name__})") from None
    if done.returncode:
        raise Refused(problem)
    return done.stdout


# --- The source ---------------------------------------------------------------------------------

def git(folder, *arguments, problem="Git couldn't check the source."):
    environment = {**os.environ, "GIT_TERMINAL_PROMPT": "0"}
    return run(["git", *arguments], problem, cwd=folder, env=environment).strip()


def check_source(env, folder):
    """Returns (kind, version name, version code, commit) for a run that may go on."""
    if need(env, "GITHUB_REPOSITORY") != REPOSITORY:
        raise Refused(f"Releases are only built in {REPOSITORY}.")
    event, ref = need(env, "GITHUB_EVENT_NAME"), need(env, "GITHUB_REF")
    if event == "workflow_dispatch":
        if ref != "refs/heads/main":
            raise Refused("A rehearsal runs on main only.")
        kind, version_name = "rehearsal", REHEARSAL_VERSION
    elif event == "push":
        match = TAG.fullmatch(ref)
        if not match:
            raise Refused("The tag has to look like android-v2.0.1, with nothing after it and no extra zeros.")
        kind, version_name = "release", match[1]
    else:
        raise Refused(f"A run started by {event} can't make a release.")

    if git(folder, "rev-parse", "--is-shallow-repository") != "false":
        raise Refused("The checkout lacks Git history, which the version code is counted from.")
    head = git(folder, "rev-parse", "--verify", "HEAD^{commit}")
    if git(folder, "rev-parse", "--verify", need(env, "GITHUB_SHA") + "^{commit}") != head:
        raise Refused("The checkout isn't the commit that started this run.")
    if kind == "release":
        check_tag(env, folder, ref, head)
    code = int(git(folder, "rev-list", "--count", "HEAD"))
    if not 1 <= code <= MAX_VERSION_CODE:
        raise Refused(f"{code} can't be a version code.")
    return kind, version_name, code, head


def check_tag(env, folder, ref, head):
    """The tag must be new, still where it was when it was pushed, and on main."""
    try:
        event = json.loads(Path(need(env, "GITHUB_EVENT_PATH")).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        raise Refused("The event that started this run can't be read.") from None
    if event.get("ref") != ref or event.get("repository", {}).get("full_name") != REPOSITORY:
        raise Refused("The event that started this run is about something else.")
    if event.get("created") is not True or event.get("deleted") is not False or event.get("forced") is not False:
        raise Refused("Only a new tag starts a release, not one that was moved or deleted.")

    listed = git(folder, "ls-remote", "origin", ref, ref + "^{}", problem="The tag can't be looked up on GitHub.")
    remote = {name: sha for sha, name in (line.split("\t") for line in listed.splitlines())}
    if ref not in remote:
        raise Refused("The tag is no longer on GitHub.")
    # An annotated tag is an object of its own, and ^{} is the commit that it names.
    commit = remote.get(ref + "^{}", remote[ref])
    if commit != head or event.get("after") not in (remote[ref], commit):
        raise Refused("The tag was moved after it was pushed.")

    git(folder, "fetch", "--quiet", "--no-tags", "origin", "+refs/heads/main:refs/remotes/origin/main",
        problem="main can't be fetched from GitHub.")
    main = git(folder, "rev-parse", "--verify", "refs/remotes/origin/main^{commit}")
    git(folder, "merge-base", "--is-ancestor", head, main, problem="The tagged commit isn't on main.")


# --- Signing ------------------------------------------------------------------------------------

def java(*arguments, problem, env=None):
    home = os.environ.get("JAVA_HOME")
    program = str(Path(home, "bin", "java")) if home else "java"
    return run([program, *map(str, arguments)], problem, env=env)


def keytool(*arguments, env):
    home = os.environ.get("JAVA_HOME")
    return [str(Path(home, "bin", "keytool")) if home else "keytool", *map(str, arguments)]


def signing_folder(env):
    return Path(need(env, "RUNNER_TEMP"), "orderpad-signing")


def write_private(path, content):
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as file:
        file.write(content)


def sign(env, version_name, output, build=None):
    """With the real key, which exists as a file only for as long as this takes."""
    expected = fingerprint(need(env, "ORDERPAD_UPLOAD_CERT_SHA256"))
    password = env.get("ORDERPAD_KEYSTORE_PASSWORD", "")
    if not password.strip():
        raise Refused("ORDERPAD_KEYSTORE_PASSWORD is missing. See docs/ANDROID_RELEASES.md.")
    try:
        text = "".join(need(env, "ORDERPAD_KEYSTORE_BASE64").lstrip("\ufeff").split())
        content = base64.b64decode(text, validate=True)
    except (binascii.Error, ValueError):
        raise Refused("ORDERPAD_KEYSTORE_BASE64 isn't base64.") from None
    with_key(env, version_name, output, password, expected, lambda path: write_private(path, content), build)


def rehearse(env, version_name, output, build=None):
    """With a key that nobody keeps. Returns its fingerprint."""
    password = secrets.token_hex(24)
    found = {}

    def create(path):
        options = {"env": {**os.environ, "REHEARSAL_PASSWORD": password}}
        common = ["-keystore", path, "-storetype", "PKCS12", "-alias", ALIAS, "-storepass:env", "REHEARSAL_PASSWORD"]
        run(keytool("-genkeypair", *common, "-keyalg", "RSA", "-keysize", "4096", "-sigalg", "SHA256withRSA",
                    "-validity", "2", "-dname", "CN=Madres Order Pad Rehearsal, O=Throwaway key", env=env),
            "The throwaway key couldn't be made.", **options)
        certificate = run(keytool("-exportcert", "-rfc", *common, env=env), "The throwaway key couldn't be read.", **options)
        lines = [line.strip() for line in certificate.splitlines()]
        encoded = "".join(lines[lines.index("-----BEGIN CERTIFICATE-----") + 1:lines.index("-----END CERTIFICATE-----")])
        found["sha256"] = hashlib.sha256(base64.b64decode(encoded)).hexdigest()

    with_key(env, version_name, output, password, lambda: found["sha256"], create, build)
    return found["sha256"]


def with_key(env, version_name, output, password, expected, create, build=None):
    folder = signing_folder(env)
    folder.mkdir(mode=0o700)
    try:
        keystore = folder / "upload.p12"
        create(keystore)
        signing = {
            "ORDERPAD_KEYSTORE": keystore.as_posix(),
            "ORDERPAD_KEYSTORE_PASSWORD": password,
            "ORDERPAD_KEY_ALIAS": ALIAS,
            "ORDERPAD_KEY_PASSWORD": password,
        }
        names = {*signing, "ORDERPAD_KEYSTORE_BASE64", "ORDERPAD_UPLOAD_CERT_SHA256"}
        environment = {name: value for name, value in env.items() if name not in names} | signing
        java(TOOLS / "CheckSigner.java", "key", ALIAS, expected() if callable(expected) else expected,
             problem="The upload key was refused.", env=environment)
        (build or gradle_bundle)(version_name, Path(output), environment)
    finally:
        shutil.rmtree(folder)


def gradle_bundle(version_name, output, environment):
    built = ANDROID / "app/build/outputs/bundle/release/app-release.aab"
    built.unlink(missing_ok=True)
    wrapper = ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew")
    # No daemon or configuration cache, which would keep the password after the build.
    command = [str(wrapper), "--no-daemon", "--no-configuration-cache", "--console=plain",
               f"-PorderpadVersionName={version_name}", ":app:bundleRelease"]
    try:
        code = subprocess.run(command, cwd=ANDROID, env=environment, timeout=2400).returncode
    except subprocess.TimeoutExpired:
        raise Refused("The signed build took too long.") from None
    if code or not built.is_file():
        raise Refused("The signed build failed.")
    output.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(built, output)


# --- Verifying ----------------------------------------------------------------------------------

def check_manifest(xml, version_name, version_code):
    try:
        manifest = ElementTree.fromstring(xml)
    except ElementTree.ParseError:
        raise Refused("The bundle's manifest can't be read.") from None
    found = {
        "package": manifest.get("package"),
        "version code": manifest.get(ANDROID_NAME + "versionCode"),
        "version name": manifest.get(ANDROID_NAME + "versionName"),
    }
    expected = {"package": play.PACKAGE, "version code": str(version_code), "version name": version_name}
    for what, value in expected.items():
        if found[what] != value:
            raise Refused(f"The bundle's {what} is {found[what]}, not {value}.")
    application = manifest.find("application")
    if application is None:
        raise Refused("The bundle's manifest has no application.")
    for flag in ("debuggable", "testOnly"):
        if application.get(ANDROID_NAME + flag, "false") != "false":
            raise Refused(f"The bundle is marked {flag}, so it isn't a release.")


def check_contents(path):
    try:
        with zipfile.ZipFile(path) as bundle:
            names = bundle.namelist()
            policy = "base/assets/privacy_policy.txt"
            if policy not in names or not bundle.read(policy).strip():
                raise Refused("The bundle lacks the privacy policy.")
    except (OSError, zipfile.BadZipFile):
        raise Refused("The bundle isn't a readable archive.") from None
    modules = {name.split("/")[0] for name in names} - {"META-INF", "BUNDLE-METADATA", "BundleConfig.pb"}
    if modules != {"base"}:
        raise Refused(f"The bundle has unexpected parts: {', '.join(sorted(modules))}.")
    native = [name.split("/") for name in names if name.startswith("base/lib/")]
    if {parts[2] for parts in native} != ABIS:
        raise Refused(f"The bundle's processors aren't exactly {' and '.join(sorted(ABIS))}.")
    for abi in ABIS:
        if ["base", "lib", abi, STATION] not in native:
            raise Refused(f"The bundle lacks the station for {abi}.")


def verify(path, bundletool, version_name, version_code, certificate):
    """Returns the bundle's SHA-256."""
    digest = sha256(path)
    print(java(TOOLS / "CheckSigner.java", "bundle", path, fingerprint(certificate), problem="The bundle's signature was refused.").strip())
    java("-jar", bundletool, "validate", f"--bundle={path}", problem="bundletool found the bundle invalid.")
    xml = java("-jar", bundletool, "dump", "manifest", f"--bundle={path}", problem="bundletool can't read the manifest.")
    check_manifest(xml, version_name, version_code)
    check_contents(path)
    if sha256(path) != digest:
        raise Refused("The bundle changed while it was being checked.")
    return digest


# --- Commands -----------------------------------------------------------------------------------

def output(env, **values):
    if env.get("GITHUB_OUTPUT"):
        with open(env["GITHUB_OUTPUT"], "a", encoding="utf-8") as file:
            file.writelines(f"{name}={value}\n" for name, value in values.items())


def summary(env, title, rows=(), text=""):
    lines = [f"## {title}", ""]
    if rows:
        lines += ["| | |", "| --- | --- |", *(f"| {name} | {value} |" for name, value in rows), ""]
    lines += [text, ""] if text else []
    if env.get("GITHUB_STEP_SUMMARY"):
        with open(env["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as file:
            file.write("\n".join(lines) + "\n")
    print("\n".join(lines))


def main(arguments, env):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("check")
    commands.add_parser("inspect")
    for name in ("sign", "rehearse", "verify", "publish"):
        command = commands.add_parser(name)
        command.add_argument("--bundle", required=True)
        command.add_argument("--version-name", required=True)
        if name in ("verify", "publish"):
            command.add_argument("--version-code", required=True, type=int)
        if name == "verify":
            command.add_argument("--bundletool", required=True)
            command.add_argument("--certificate", required=True)
        if name == "publish":
            command.add_argument("--sha256", required=True)
    given = parser.parse_args(arguments)
    try:
        command_named(given, env)
    except (Refused, play.Unclear) as e:
        lines = str(e).replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::error::{lines}" if env.get("GITHUB_ACTIONS") else f"Refused: {e}", flush=True)
        if given.command == "publish":
            summary(env, "Not confirmed on Google Play", text=str(e))
        return 1
    return 0


def command_named(given, env):
    if given.command == "check":
        kind, version_name, code, commit = check_source(env, ANDROID)
        output(env, kind=kind, version_name=version_name, version_code=code, commit=commit)
        print(f"A {kind}: version {version_name}, code {code}, commit {commit}")
    elif given.command == "sign":
        sign(env, given.version_name, given.bundle)
    elif given.command == "rehearse":
        output(env, certificate=rehearse(env, given.version_name, given.bundle))
    elif given.command == "verify":
        digest = verify(given.bundle, given.bundletool, given.version_name, given.version_code, given.certificate)
        output(env, sha256=digest)
        rows = [("Package", f"`{play.PACKAGE}`"), ("Version", f"{given.version_name}, code {given.version_code}"),
                ("Commit", f"`{env.get('GITHUB_SHA', 'unknown')}`"), ("Bundle SHA-256", f"`{digest}`"),
                ("Signer SHA-256", f"`{fingerprint(given.certificate)}`")]
        summary(env, "Bundle verified", rows, "Nothing has been sent to Google Play at this point.")
    elif given.command == "inspect":
        state = play.Play(need(env, "PLAY_ACCESS_TOKEN")).look()
        bundles = "\n".join(f"- code {code}: `{digest}`" for code, digest in sorted(state.bundles.items()))
        print(f"Tracks:\n{state.describe()}\n\nBundles:\n{bundles or '- none'}\n\nNothing was changed.")
    else:
        publish(given, env)


def publish(given, env, connect=play.Play):
    def confirm_source():
        kind, version_name, code, commit = check_source(env, ANDROID)
        if (kind, version_name, code) != ("release", given.version_name, given.version_code):
            raise Refused("This run isn't a release of that version.")
        return commit

    commit = confirm_source()
    release = play.Release(given.bundle, given.sha256, given.version_name, given.version_code)
    client = connect(need(env, "PLAY_ACCESS_TOKEN"))
    track = env.get("PLAY_INTERNAL_TRACK", "").strip()
    outcome = play.publish(client, release, track, confirm_source)
    rows = [("Outcome", outcome), ("Package", f"`{play.PACKAGE}`"), ("Tag", f"`{env['GITHUB_REF_NAME']}`"), ("Commit", f"`{commit}`"),
            ("Version", f"{given.version_name}, code {given.version_code}"), ("Bundle SHA-256", f"`{given.sha256}`"),
            ("Track", f"`{track}` (internal testing)")]
    summary(env, "On Google Play's internal testing track", rows,
            "Google Play's API lists this release on the track. That isn't yet proof that a device can get it: "
            "Google may take a while, so check for the update on a tester's device.")


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], os.environ))
