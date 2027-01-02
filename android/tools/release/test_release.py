"""Tests for the release tools and their workflow. From the android folder:

    python tools/release/test_release.py

They use temporary Git repositories, throwaway keys and a pretend Google Play on this computer.
They never read keystore.properties or a real key, and never contact Google or GitHub.
"""
import base64
import contextlib
import hashlib
import http.server
import io
import json
import os
import re
import subprocess
import tempfile
import threading
import unittest
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import play
import release
from play import Refused, Release, Unclear

ROOT = release.ANDROID.parent
TOKEN = "ya29.test-token-that-must-not-show"
ZEROS = "0" * 40


def quiet(action, *arguments, **options):
    with contextlib.redirect_stdout(io.StringIO()) as out:
        result = action(*arguments, **options)
    return result, out.getvalue()


class Folder(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(temporary.cleanup)
        self.folder = Path(temporary.name).resolve()


class SourceTest(Folder):
    """Which runs may build, and as which version."""

    def setUp(self):
        super().setUp()
        self.origin, self.work = self.folder / "origin.git", self.folder / "work"
        self.git("init", "-q", "--bare", "-b", "main", str(self.origin), folder=self.folder)
        self.git("clone", "-q", str(self.origin), str(self.work), folder=self.folder)
        for name, value in {"user.name": "Test", "user.email": "test@example.invalid", "commit.gpgsign": "false", "tag.gpgsign": "false"}.items():
            self.git("config", name, value)
        self.git("checkout", "-q", "-b", "main")
        for number in range(3):
            self.commit(f"Commit {number}")
        self.git("push", "-q", "origin", "main")

    def git(self, *arguments, folder=None):
        done = subprocess.run(["git", *arguments], cwd=folder or self.work, capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stderr)
        return done.stdout.strip()

    def commit(self, text):
        self.git("commit", "-q", "--allow-empty", "-m", text)

    def push_tag(self, tag="android-v2.0.1", annotated=True, checkout=True):
        self.git("tag", *(["-a", "-m", "A release"] if annotated else []), tag)
        self.git("push", "-q", "origin", f"refs/tags/{tag}")
        commit, tagged = self.git("rev-parse", f"{tag}^{{commit}}"), self.git("rev-parse", tag)
        if checkout:
            self.git("checkout", "-q", "--detach", commit)
        return self.environment(f"refs/tags/{tag}", commit, after=tagged)

    def environment(self, ref, commit, name="push", repository=release.REPOSITORY, **event):
        event = {"ref": ref, "before": ZEROS, "after": commit, "created": True, "deleted": False, "forced": False,
                 "repository": {"full_name": repository}} | event
        path = self.folder / "event.json"
        path.write_text(json.dumps(event), encoding="utf-8")
        return {"GITHUB_REPOSITORY": repository, "GITHUB_EVENT_NAME": name, "GITHUB_REF": ref, "GITHUB_SHA": commit, "GITHUB_EVENT_PATH": str(path)}

    def check(self, env, folder=None):
        return release.check_source(env, folder or self.work)

    def refused(self, text, env, folder=None):
        with self.assertRaisesRegex(Refused, text):
            self.check(env, folder)

    def test_new_tags_on_main(self):
        for annotated, tag, version in ((True, "android-v2.0.1", "2.0.1"), (False, "android-v0.0.10", "0.0.10")):
            with self.subTest(tag):
                env = self.push_tag(tag, annotated)
                self.assertEqual(("release", version, 3, env["GITHUB_SHA"]), self.check(env))

    def test_version_code_is_the_tagged_commits_own_count(self):
        env = self.push_tag(checkout=False)
        self.commit("main goes on")
        self.git("push", "-q", "origin", "main")
        self.git("checkout", "-q", "--detach", env["GITHUB_SHA"])
        self.assertEqual(3, self.check(env)[2])

    def test_malformed_tags(self):
        commit = self.git("rev-parse", "HEAD")
        for tag in ("android-v2.0", "android-v2.0.1.4", "android-v2.0.1-beta", "android-v02.0.1", "android-v2.00.1", "android-v2.0.01",
                    "android-v2.0.1\n", "android-v٢.0.1", "android-v-2.0.1", "android-v2.0.1 ", "android-v$(id).0.1", "android-v", "station-v2.0.1",
                    "x/android-v2.0.1", "Android-v2.0.1"):
            with self.subTest(tag):
                env = self.environment(f"refs/tags/{tag}", commit)
                self.assertRaises(Refused, self.check, env)

    def test_branch_named_like_a_tag(self):
        self.refused("has to look like", self.environment("refs/heads/android-v2.0.1", self.git("rev-parse", "HEAD")))

    def test_other_repositories_and_events(self):
        env = self.push_tag()
        self.refused("only built in", env | {"GITHUB_REPOSITORY": "someone/madres-order-pad-android"})
        for event in ("pull_request", "pull_request_target", "create", "release", "schedule", "workflow_run", "repository_dispatch"):
            with self.subTest(event):
                self.refused("can't make a release", env | {"GITHUB_EVENT_NAME": event})

    def test_dispatch_is_only_ever_a_rehearsal_on_main(self):
        commit = self.git("rev-parse", "HEAD")
        env = self.environment("refs/heads/main", commit, name="workflow_dispatch")
        self.assertEqual(("rehearsal", "0.0.0", 3, commit), self.check(env))
        tagged = self.push_tag() | {"GITHUB_EVENT_NAME": "workflow_dispatch"}
        self.refused("on main only", tagged)
        self.refused("on main only", env | {"GITHUB_REF": "refs/heads/other"})

    def test_moved_deleted_and_old_tags(self):
        env = self.push_tag()
        event = json.loads(Path(env["GITHUB_EVENT_PATH"]).read_text())
        for change in ({"created": False}, {"deleted": True}, {"forced": True}, {"created": None}):
            with self.subTest(change):
                Path(env["GITHUB_EVENT_PATH"]).write_text(json.dumps(event | change))
                self.refused("Only a new tag", env)
        Path(env["GITHUB_EVENT_PATH"]).write_text(json.dumps(event | {"ref": "refs/tags/android-v9.9.9"}))
        self.refused("about something else", env)
        Path(env["GITHUB_EVENT_PATH"]).write_text(json.dumps(event))
        self.check(env)
        # The same commit under a new tag object is still a tag that was moved.
        self.git("tag", "-f", "-a", "-m", "Another", "android-v2.0.1", env["GITHUB_SHA"])
        self.git("push", "-q", "-f", "origin", "refs/tags/android-v2.0.1")
        self.refused("was moved", env)
        self.git("checkout", "-q", "main")
        self.commit("Another commit")
        self.git("push", "-q", "origin", "main")
        self.git("tag", "-f", "android-v2.0.1", "main")
        self.git("push", "-q", "-f", "origin", "refs/tags/android-v2.0.1")
        self.git("checkout", "-q", "--detach", env["GITHUB_SHA"])
        self.refused("was moved", env)
        self.git("push", "-q", "origin", ":refs/tags/android-v2.0.1")
        self.refused("no longer on GitHub", env)

    def test_commit_off_main(self):
        self.git("checkout", "-q", "-b", "side")
        self.commit("Not on main")
        self.refused("isn't on main", self.push_tag())

    def test_main_rewound_after_the_check(self):
        env = self.push_tag()
        self.check(env)
        self.git("push", "-q", "-f", "origin", "main~1:refs/heads/main")
        self.refused("isn't on main", env)

    def test_checkout_of_another_commit(self):
        env = self.push_tag()
        self.git("checkout", "-q", "--detach", "HEAD~1")
        self.refused("isn't the commit", env)

    def test_shallow_checkout(self):
        env = self.push_tag()
        shallow = self.folder / "shallow"
        self.git("clone", "-q", "--depth", "1", self.origin.as_uri(), str(shallow), folder=self.folder)
        self.refused("lacks Git history", env, shallow)

    def test_unreachable_remote(self):
        env = self.push_tag()
        self.git("remote", "set-url", "origin", str(self.folder / "gone.git"))
        self.refused("can't be looked up", env)

    def test_missing_values(self):
        env = self.push_tag()
        for name in env:
            with self.subTest(name):
                self.assertRaises(Refused, self.check, {key: value for key, value in env.items() if key != name})


class SignerTest(unittest.TestCase):
    """Real keytool, jarsigner and CheckSigner.java, with throwaway keys."""
    PASSWORD = "a throwaway password"

    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        cls.addClassCleanup(temporary.cleanup)
        cls.folder = Path(temporary.name).resolve()
        cls.environment = {**os.environ, "PW": cls.PASSWORD}
        keys = {"good.p12": (release.ALIAS, "CN=Good"), "other.p12": (release.ALIAS, "CN=Other"),
                "debug.p12": (release.ALIAS, "CN=Android Debug, O=Android, C=US"), "name.p12": ("another-app-upload", "CN=Name")}
        with ThreadPoolExecutor() as pool:
            list(pool.map(lambda item: cls.key(item[0], *item[1]), keys.items()))
        (cls.folder / "two.p12").write_bytes((cls.folder / "good.p12").read_bytes())
        cls.key("two.p12", "another-app-upload", "CN=Second")
        cls.good = cls.certificate("good.p12")
        cls.signed = cls.folder / "signed.aab"
        with zipfile.ZipFile(cls.signed, "w", zipfile.ZIP_DEFLATED) as bundle:
            bundle.writestr("BundleConfig.pb", "config")
            bundle.writestr("base/manifest/AndroidManifest.xml", "manifest " * 50)
        cls.unsigned = cls.folder / "unsigned.aab"
        cls.unsigned.write_bytes(cls.signed.read_bytes())
        cls.sign(cls.signed, "good.p12")

    @classmethod
    def tool(cls, name, *arguments):
        home = os.environ.get("JAVA_HOME")
        program = str(Path(home, "bin", name)) if home else name
        return subprocess.run([program, *map(str, arguments)], env=cls.environment, check=True, capture_output=True).stdout

    @classmethod
    def key(cls, file, alias, owner):
        cls.tool("keytool", "-genkeypair", "-keystore", cls.folder / file, "-storetype", "PKCS12", "-alias", alias, "-storepass:env", "PW",
                 "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", owner)

    @classmethod
    def certificate(cls, file, alias=release.ALIAS):
        return hashlib.sha256(cls.tool("keytool", "-exportcert", "-keystore", cls.folder / file, "-alias", alias, "-storepass:env", "PW")).hexdigest()

    @classmethod
    def sign(cls, path, file, name="UPLOAD"):
        cls.tool("jarsigner", "-keystore", cls.folder / file, "-storepass:env", "PW", "-sigfile", name, path, release.ALIAS)

    def run_checks(self, cases):
        """Each case: what to run, and the text that it must refuse with, or None to pass."""
        def one(case):
            name, arguments, env, expected = case
            home = os.environ.get("JAVA_HOME")
            java = str(Path(home, "bin", "java")) if home else "java"
            done = subprocess.run([java, str(release.TOOLS / "CheckSigner.java"), *map(str, arguments)], env=env, capture_output=True, text=True)
            return name, expected, done
        with ThreadPoolExecutor(4) as pool:
            for name, expected, done in pool.map(one, cases):
                with self.subTest(name):
                    self.assertNotIn(self.PASSWORD, done.stdout + done.stderr)
                    if expected is None:
                        self.assertEqual(0, done.returncode, done.stderr)
                    else:
                        self.assertEqual(1, done.returncode, done.stderr)
                        self.assertIn(expected, done.stderr)

    def test_keystores(self):
        def case(name, file, expected, certificate=self.good, password=self.PASSWORD):
            env = {**os.environ, "ORDERPAD_KEYSTORE": str(self.folder / file), "ORDERPAD_KEYSTORE_PASSWORD": password}
            return name, ["key", release.ALIAS, certificate], env, expected
        (self.folder / "junk.p12").write_bytes(b"not a keystore")
        self.run_checks([
            case("the app's own key", "good.p12", None),
            case("a second private key", "two.p12", "holds 2 entries"),
            case("another alias", "name.p12", "isn't named"),
            case("another key", "other.p12", "has another certificate"),
            case("a debug key", "debug.p12", "debug key", self.certificate("debug.p12")),
            case("a wrong password", "good.p12", "can't be opened", password="wrong"),
            case("not a keystore", "junk.p12", "can't be opened"),
        ])

    def test_bundles(self):
        def changed(name, change):
            path = self.folder / f"{name}.aab"
            path.write_bytes(self.signed.read_bytes())
            change(path)
            return path

        def add(path, mode="a"):
            with zipfile.ZipFile(path, mode) as bundle:
                bundle.writestr("base/lib/x86_64/extra.so", "extra")

        def rewrite(path, edit):
            with zipfile.ZipFile(path) as bundle:
                files = [(name, bundle.read(name)) for name in bundle.namelist()]
            with zipfile.ZipFile(path, "w") as bundle:
                for name, content in edit(files):
                    bundle.writestr(name, content)

        part = "base/manifest/AndroidManifest.xml"
        cases = {
            "signed": (self.signed, None),
            "unsigned": (self.unsigned, "isn't signed"),
            "added": (changed("added", add), "isn't signed: base/lib/x86_64/extra.so"),
            "added in META-INF": (changed("meta", lambda p: rewrite(p, lambda f: [*f, ("META-INF/services/x", b"x")])), "isn't signed: META-INF/services/x"),
            "altered": (changed("altered", lambda p: rewrite(p, lambda f: [(n, b"x" if n == part else c) for n, c in f])), "changed after signing"),
            "removed": (changed("removed", lambda p: rewrite(p, lambda f: [(n, c) for n, c in f if n != part])), "was removed"),
            "signed twice": (changed("twice", lambda p: self.sign(p, "other.p12", "SECOND")), "more than one signer"),
        }
        self.run_checks([(name, ["bundle", path, self.good], self.environment, expected) for name, (path, expected) in cases.items()]
                        + [("wrong signer", ["bundle", self.signed, self.certificate("other.p12")], self.environment, "has another certificate")])


class KeyHandlingTest(Folder):
    """That the key is a file only while it is used, and reaches only the build."""

    def setUp(self):
        super().setUp()
        self.env = {**os.environ, "RUNNER_TEMP": str(self.folder)}
        self.made = []

    def build(self, version_name, path, environment):
        self.made.append((version_name, environment))
        self.assertTrue(Path(environment["ORDERPAD_KEYSTORE"]).is_file())
        if os.name != "nt":
            self.assertEqual(0o700, release.signing_folder(self.env).stat().st_mode & 0o777)

    def left(self):
        return [path.name for path in self.folder.iterdir()]

    def test_rehearsal_then_signing(self):
        certificate = release.rehearse(self.env, "0.0.0", self.folder / "out.aab", self.build)
        self.assertRegex(certificate, r"^[0-9a-f]{64}$")
        self.assertEqual([], self.left())
        environment = self.made[0][1]
        self.assertEqual(environment["ORDERPAD_KEYSTORE_PASSWORD"], environment["ORDERPAD_KEY_PASSWORD"])

        def keep(version_name, path, environment):
            self.content = Path(environment["ORDERPAD_KEYSTORE"]).read_bytes()
            self.password = environment["ORDERPAD_KEYSTORE_PASSWORD"]
        certificate = release.rehearse(self.env, "0.0.0", self.folder / "out.aab", keep)
        encoded = base64.encodebytes(self.content).decode()
        real = self.env | {"ORDERPAD_KEYSTORE_BASE64": "\ufeff" + encoded, "ORDERPAD_KEYSTORE_PASSWORD": self.password,
                           "ORDERPAD_UPLOAD_CERT_SHA256": ":".join(re.findall("..", certificate.upper()))}
        release.sign(real, "2.0.1", self.folder / "out.aab", self.build)
        version_name, environment = self.made[-1]
        self.assertEqual(("2.0.1", release.ALIAS, self.password),
                         (version_name, environment["ORDERPAD_KEY_ALIAS"], environment["ORDERPAD_KEY_PASSWORD"]))
        self.assertNotIn("ORDERPAD_KEYSTORE_BASE64", environment)
        self.assertEqual([], self.left())

        def fail(*_):
            raise Refused("The signed build failed.")
        for name, change, build in (("failed build", {}, fail), ("wrong signer", {"ORDERPAD_UPLOAD_CERT_SHA256": "a" * 64}, self.build)):
            with self.subTest(name):
                count = len(self.made)
                self.assertRaises(Refused, release.sign, real | change, "2.0.1", self.folder / "out.aab", build)
                self.assertEqual(count, len(self.made))
                self.assertEqual([], self.left())
        for name, value in (("ORDERPAD_KEYSTORE_BASE64", ""), ("ORDERPAD_KEYSTORE_BASE64", "not base64!"), ("ORDERPAD_KEYSTORE_PASSWORD", ""),
                            ("ORDERPAD_UPLOAD_CERT_SHA256", ""), ("ORDERPAD_UPLOAD_CERT_SHA256", "AB:CD")):
            with self.subTest(f"{name}={value}"):
                with self.assertRaises(Refused) as caught:
                    release.sign(real | {name: value}, "2.0.1", self.folder / "out.aab", self.build)
                self.assertNotIn(self.password, str(caught.exception))
                self.assertEqual([], self.left())


class ContentsTest(Folder):
    MANIFEST = ('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}" android:versionCode="{code}" '
                'android:versionName="{name}"><application {flags}/></manifest>')

    def manifest(self, package=play.PACKAGE, code=66, name="2.0.1", flags=""):
        release.check_manifest(self.MANIFEST.format(package=package, code=code, name=name, flags=flags), "2.0.1", 66)

    def test_manifest(self):
        self.manifest()
        self.manifest(flags='android:debuggable="false"')
        for name, change in {"package": {"package": "com.example"}, "code": {"code": 65}, "name": {"name": "2.0.0"},
                             "debuggable": {"flags": 'android:debuggable="true"'}, "testOnly": {"flags": 'android:testOnly="true"'}}.items():
            with self.subTest(name):
                self.assertRaises(Refused, self.manifest, **change)
        self.assertRaises(Refused, release.check_manifest, "<manifest", "2.0.1", 66)

    def contents(self, change):
        files = {"BundleConfig.pb": "x", "META-INF/A.SF": "x", "base/assets/privacy_policy.txt": "h1\tPolicy",
                 "base/lib/arm64-v8a/libgojni.so": "x", "base/lib/x86_64/libgojni.so": "x"}
        files = {name: text for name, text in (files | change).items() if text is not None}
        path = self.folder / "app.aab"
        with zipfile.ZipFile(path, "w") as bundle:
            for name, text in files.items():
                bundle.writestr(name, text)
        release.check_contents(path)

    def test_contents(self):
        self.contents({})
        arm = "base/lib/arm64-v8a/libgojni.so"
        for name, change in {"no policy": {"base/assets/privacy_policy.txt": None}, "empty policy": {"base/assets/privacy_policy.txt": " "},
                             "one ABI": {arm: None}, "extra ABI": {"base/lib/x86/libgojni.so": "x"}, "another module": {"extra/a": "x"},
                             "no station": {arm: None, "base/lib/arm64-v8a/other.so": "x"}}.items():
            with self.subTest(name):
                self.assertRaises(Refused, self.contents, change)


class PretendPlay(http.server.ThreadingHTTPServer):
    """Enough of the Publisher API to publish to, with faults that a test can ask for."""

    def __init__(self):
        self.tracks = {"production": [], "beta": [], "internal": [{"name": "2.0.0", "versionCodes": ["50"], "status": "completed"}]}
        self.bundles = {50: "a" * 64}
        self.edits, self.requests, self.faults, self.bad = {}, [], {}, []
        super().__init__(("127.0.0.1", 0), PretendPlay.Handler)
        threading.Thread(target=self.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True).start()

    def sent(self, text):
        return [line for line in self.requests if text in line]

    def handle_error(self, request, client_address):
        pass

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def answer(self, status, body):
            content = body if isinstance(body, bytes) else json.dumps(body).encode()
            self.send_response(status)
            self.send_header("Content-Length", str(len(content)))
            if status == 302:
                self.send_header("Location", "http://127.0.0.1:9/elsewhere")
            self.end_headers()
            self.wfile.write(content)

        def handle_one(self):
            server, url = self.server, urlsplit(self.path)
            body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
            line = f"{self.command} {self.path}"
            server.requests.append(line)
            if self.headers.get("Authorization") != "Bearer " + TOKEN:
                server.bad.append("no token")
            prefix = f"/androidpublisher/v3/applications/{play.PACKAGE}/edits"
            upload = url.path.startswith("/upload")
            path = url.path.removeprefix("/upload")
            if not path.startswith(prefix):
                server.bad.append(line)
                return self.answer(404, {})
            rest = path[len(prefix):]
            # "commit-after" makes the change and then loses the answer.
            kind = {"": "insert"}.get(rest) or ("commit" if rest.endswith(":commit") else "validate" if rest.endswith(":validate")
                    else "upload" if upload else f"{self.command} {rest.split('/')[2] if rest.count('/') > 1 else 'edit'}")
            fault = server.faults.get(kind)
            if fault and fault[0]:
                answer = fault.pop(0)
                if answer == "hang up":
                    return self.connection.close()
                return self.answer(*answer)
            if kind == "insert":
                edit = f"edit-{len(server.edits) + 1}"
                server.edits[edit] = {"tracks": json.loads(json.dumps(server.tracks)), "bundles": dict(server.bundles)}
                return self.answer(200, {"id": edit})
            edit = re.match(r"/([\w-]+)", rest)[1]
            state = server.edits.get(edit)
            if state is None:
                return self.answer(404, {"error": {"message": "No edit"}})
            if kind == "GET tracks":
                return self.answer(200, {"tracks": [{"track": n, "releases": r} if r else {"track": n} for n, r in state["tracks"].items()]})
            if kind == "GET bundles":
                return self.answer(200, {"bundles": [{"versionCode": c, "sha256": s} for c, s in state["bundles"].items()]})
            if kind == "GET apks":
                return self.answer(200, {})
            if kind == "upload":
                code = server.reads_code
                state["bundles"][code] = hashlib.sha256(body).hexdigest()
                return self.answer(200, {"versionCode": code, "sha256": server.faults.get("digest") or state["bundles"][code]})
            if kind == "PUT tracks":
                wanted = json.loads(body)
                state["tracks"][rest.split("/")[3]] = wanted["releases"]
                return self.answer(200, wanted)
            if kind == "validate":
                return self.answer(200, {"id": edit})
            if kind == "commit":
                if parse_qs(url.query) != {"changesInReviewBehavior": ["ERROR_IF_IN_REVIEW"]}:
                    server.bad.append(line)
                server.tracks, server.bundles = state["tracks"], state["bundles"]
                server.edits.clear()
                if "commit-after" in server.faults:
                    answer = server.faults["commit-after"]
                    return self.connection.close() if answer == "hang up" else self.answer(*answer)
                return self.answer(200, {"id": edit})
            if kind == "DELETE edit":
                del server.edits[edit]
                return self.answer(204, b"")
            server.bad.append(line)
            self.answer(404, {})

        do_GET = do_POST = do_PUT = do_DELETE = do_PATCH = handle_one


class PublishTest(Folder):
    def setUp(self):
        super().setUp()
        self.play = PretendPlay()
        self.addCleanup(self.play.server_close)
        self.addCleanup(self.play.shutdown)
        self.play.reads_code = 66
        bundle = self.folder / "app.aab"
        bundle.write_bytes(os.urandom(200_000))
        self.release = Release(str(bundle), release.sha256(bundle), "2.0.1", 66)
        self.waits, self.confirmed = [], 0

    def confirm(self):
        self.confirmed += 1

    def publish(self, track="internal", change=None, confirm=None):
        client = play.Play(TOKEN, f"http://127.0.0.1:{self.play.server_port}", sleep=self.waits.append, timeout=5, upload_timeout=5)
        given = self.release if change is None else Release(**{**self.release.__dict__, **change})
        try:
            result, output = quiet(play.publish, client, given, track, confirm or self.confirm)
        finally:
            self.assertEqual([], self.play.bad)
        self.assertNotIn(TOKEN, output)
        return result

    def refused(self, text, commits=0, writes=0, **options):
        before = json.dumps([self.play.tracks, self.play.bundles], default=str)
        with self.assertRaisesRegex(Refused, text) as caught:
            self.publish(**options)
        self.assertNotIn(TOKEN, str(caught.exception))
        self.assertEqual(commits, len(self.play.sent(":commit")))
        if not commits:
            self.assertEqual(before, json.dumps([self.play.tracks, self.play.bundles], default=str))
            self.assertEqual({}, self.play.edits, "an edit was left behind")
        if not writes:
            self.assertEqual([], self.play.sent("/upload") + self.play.sent("PUT"))
        return str(caught.exception)

    def test_success(self):
        self.assertEqual("Published", self.publish())
        self.assertEqual([{"name": "2.0.1 (66)", "versionCodes": ["66"], "status": "completed"}], self.play.tracks["internal"])
        self.assertEqual(([], []), (self.play.tracks["production"], self.play.tracks["beta"]))
        self.assertEqual(self.release.sha256, self.play.bundles[66])
        self.assertEqual((1, 1, 1, 2), (len(self.play.sent(":commit")), len(self.play.sent("/upload")), len(self.play.sent("PUT")), self.confirmed))
        self.assertEqual({}, self.play.edits)
        # Nothing but the edit, its lists, the bundle and the track was touched.
        self.assertFalse([line for line in self.play.requests if re.search("listings|testers|details|countryAvail|production|beta", line)])

    def test_track_called_qa(self):
        self.play.tracks["qa"] = self.play.tracks.pop("internal")
        self.assertEqual("Published", self.publish(track="qa"))
        self.assertEqual(["66"], self.play.tracks["qa"][0]["versionCodes"])

    def test_track_in_doubt(self):
        self.assertIn("`internal`: 2.0.0, code 50, completed", self.refused("isn't confirmed yet", track=""))
        for track in ("production", "beta", "qa", "Internal", "internal ", "wear:internal"):
            with self.subTest(track):
                self.refused("doesn't match", track=track)
        self.play.tracks["qa"] = []
        self.refused("more than one track")
        del self.play.tracks["qa"], self.play.tracks["internal"]
        self.play.tracks |= {"internal-2": [], "wear:internal": []}
        self.refused("no track named")

    def test_track_without_a_finished_release(self):
        self.play.tracks["internal"] = []
        self.refused("has no release")
        self.play.tracks["internal"] = [{"versionCodes": ["50"], "status": "completed"}, {"versionCodes": ["51"], "status": "draft"}]
        self.refused("unfinished release")

    def test_used_and_stale_codes(self):
        self.play.bundles[66] = "b" * 64
        self.refused("already has version code 66")
        del self.play.bundles[66]
        self.play.bundles[67] = "b" * 64
        self.refused("lower than 67")
        del self.play.bundles[67]
        self.play.tracks["production"] = [{"versionCodes": ["70"], "status": "completed"}]
        self.refused("lower than 70")

    def test_repeat_of_a_live_release(self):
        self.publish()
        self.play.requests.clear()
        self.assertIn("Already live", self.publish())
        self.assertEqual([], [line for line in self.play.requests if "/upload" in line or ":commit" in line or "PUT" in line])
        self.play.bundles[66] = "c" * 64
        self.refused("already live with another bundle")
        del self.play.bundles[66]
        self.refused("doesn't say which bundle")
        self.play.bundles[66] = self.release.sha256
        self.play.tracks["internal"][0]["status"] = "halted"
        self.refused("not as one completed release")

    def test_changed_bundle(self):
        self.refused("isn't the one that was verified", change={"sha256": "d" * 64})
        self.assertEqual([], self.play.requests)

    def test_what_google_received(self):
        self.play.reads_code = 65
        self.refused("another version code", writes=1)
        self.play.reads_code = 66
        self.play.faults["digest"] = "e" * 64
        self.refused("another SHA-256", writes=1)

    def test_source_that_changes_meanwhile(self):
        def moved_at(call):
            def confirm():
                self.confirmed += 1
                if self.confirmed == call:
                    raise Refused("The tag was moved after it was pushed.")
            return confirm
        self.refused("was moved", confirm=moved_at(1))
        self.assertEqual([], self.play.requests)
        self.confirmed = 0
        self.refused("was moved", writes=1, confirm=moved_at(2))

    def test_refusals_by_google(self):
        for kind, writes in (("insert", 0), ("GET tracks", 0), ("upload", 1), ("PUT tracks", 1), ("validate", 1)):
            with self.subTest(kind):
                self.play.faults = {kind: [(403, {"error": {"status": "PERMISSION_DENIED", "message": "The caller does not have permission"}})]}
                self.assertIn("PERMISSION_DENIED", self.refused("HTTP 403", writes=writes))

    def test_lost_answers_before_the_commit(self):
        for kind in ("insert", "upload", "PUT tracks", "validate"):
            with self.subTest(kind):
                self.play.requests.clear()
                self.play.faults = {kind: [(503, b"<html>try again</html>")]}
                self.refused("Nothing was published", writes=1)
                self.assertLessEqual(len(self.play.sent("/upload")), 1)
        self.play.faults = {"GET tracks": [(503, {}), "hang up"]}
        self.assertEqual("Published", self.publish())

    def test_review_in_progress(self):
        self.play.faults = {"commit": [(400, {"error": {"message": "Changes are in review.", "errors": [{"reason": "changesInReview"}]}})]}
        message = self.refused("never cancels a review", commits=1, writes=1)
        self.assertIn("changesInReview: Changes are in review.", message)
        self.assertEqual({}, self.play.edits)
        self.assertEqual(["50"], self.play.tracks["internal"][0]["versionCodes"])

    def test_commit_that_worked_but_lost_its_answer(self):
        for answer in ("hang up", (500, {}), (200, b"not JSON"), (200, {"id": "other"})):
            with self.subTest(answer):
                self.play.__dict__.update(tracks={"internal": [{"versionCodes": ["50"], "status": "completed"}]}, bundles={50: "a" * 64}, requests=[])
                self.play.faults = {"commit-after": answer}
                self.assertIn("confirmed it", self.publish())
                self.assertEqual(1, len(self.play.sent(":commit")))

    def test_commit_that_got_lost(self):
        self.play.faults = {"commit": ["hang up"]}
        self.refused("isn't confirmed", commits=1, writes=1)
        self.assertEqual(1, len(self.play.sent(":commit")))
        self.assertEqual(["50"], self.play.tracks["internal"][0]["versionCodes"])
        # Running it again looks first, and then publishes once.
        self.assertEqual("Published", self.publish())

    def test_redirect_is_not_followed(self):
        self.play.faults = {"insert": [(302, {})]}
        self.refused("HTTP 302")

    def test_error_text_is_filtered(self):
        secret = "A" * 50
        body = {"error": {"status": "X", "message": f"Bearer {TOKEN} me@example.com https://x.test/?k={secret} {secret}\n::set-output::a"}}
        text = play.reason_of(json.dumps(body))
        for hidden in (TOKEN, secret, "example.com", "x.test", "\n"):
            self.assertNotIn(hidden, text)
        for odd in ("", "[]", '{"error": 5}', '{"error": {"errors": 5}}', "<html>"):
            play.reason_of(odd)

    def test_token(self):
        for token in ("", None, "two words", "line\nbreak"):
            self.assertRaises(Refused, play.Play, token)
        self.assertEqual("https://androidpublisher.googleapis.com", play.Play(TOKEN).api.geturl())

    def test_command_reports_and_refuses(self):
        """The publish command, with the run's own checks replaced."""
        summary = self.folder / "summary.md"
        env = {"PLAY_ACCESS_TOKEN": TOKEN, "PLAY_INTERNAL_TRACK": "internal", "GITHUB_REF_NAME": "android-v2.0.1", "GITHUB_STEP_SUMMARY": str(summary)}
        arguments = ["publish", "--bundle", self.release.path, "--sha256", self.release.sha256, "--version-name", "2.0.1", "--version-code", "66"]
        original, connect = release.check_source, release.publish.__defaults__
        self.addCleanup(setattr, release, "check_source", original)
        self.addCleanup(setattr, release.publish, "__defaults__", connect)
        address = f"http://127.0.0.1:{self.play.server_port}"
        release.publish.__defaults__ = (lambda token: play.Play(token, address, sleep=self.waits.append),)
        for source in (("rehearsal", "2.0.1", 66, "c" * 40), ("release", "2.0.1", 67, "c" * 40)):
            release.check_source = lambda *_: source
            self.assertEqual(1, quiet(release.main, arguments, env)[0])
            self.assertEqual([], self.play.requests)
        release.check_source = lambda *_: ("release", "2.0.1", 66, "c" * 40)
        code, output = quiet(release.main, arguments, env)
        self.assertEqual(0, code, output)
        text = summary.read_text(encoding="utf-8")
        for part in ("Published", play.PACKAGE, "android-v2.0.1", "c" * 40, "2.0.1, code 66", self.release.sha256, "`internal`"):
            self.assertIn(part, text)
        self.assertNotIn(TOKEN, text + output)


class WorkflowTest(unittest.TestCase):
    """What in the workflow keeps a release apart from everything else."""

    @classmethod
    def setUpClass(cls):
        cls.files = {path.name: path.read_text(encoding="utf-8") for path in (ROOT / ".github/workflows").glob("*.yml")}
        cls.text = cls.files["android-internal.yml"]
        cls.action = (ROOT / ".github/actions/android-tools/action.yml").read_text(encoding="utf-8")
        cls.head, jobs = cls.text.split("\njobs:\n")
        parts = re.split(r"(?m)^  ([\w-]+):\n", jobs)
        cls.jobs = dict(zip(parts[1::2], parts[2::2]))

    def test_triggers(self):
        triggers = re.search(r"(?ms)^on:\n(.*?)^\S", self.head)[1]
        self.assertEqual("push: tags: ['android-v*'] workflow_dispatch:", " ".join(re.sub("#.*", "", triggers).split()))

    def test_only_tags_reach_the_protected_jobs(self):
        self.assertEqual({"check", "test", "rehearse", "sign", "publish"}, set(self.jobs))
        for name, job in self.jobs.items():
            condition = re.search(r"(?m)^    if: (.*)$", job)[1]
            protected = name in ("sign", "publish")
            self.assertEqual(protected, "github.event_name == 'push' && github.ref_type == 'tag'" in condition, name)
            self.assertEqual(protected, "needs.check.outputs.kind == 'release'" in condition, name)
            self.assertEqual(protected, "environment:" in job, name)
            self.assertNotIn("always()", condition)
            self.assertNotIn("continue-on-error", job)
        self.assertIn("github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main'", self.jobs["rehearse"])
        self.assertIn("github.repository == 'castab/madres-order-pad-android'", self.jobs["check"])
        self.assertIn("needs: [check, test]", self.jobs["sign"])
        self.assertIn("needs: [check, test, sign]", self.jobs["publish"])

    def test_permissions_and_secrets(self):
        self.assertIn("\npermissions: {}\n", self.head)
        self.assertEqual(["publish"], [name for name, job in self.jobs.items() if "id-token" in job])
        self.assertEqual(["sign"], [name for name, job in self.jobs.items() if "secrets." in job])
        self.assertEqual({"ORDERPAD_KEYSTORE_BASE64", "ORDERPAD_KEYSTORE_PASSWORD"}, set(re.findall(r"secrets\.(\w+)", self.text)))
        self.assertNotRegex(self.text, r": write(?<!id-token: write)")
        self.assertNotIn("gh release", self.text)
        # One step alone gets the secrets.
        steps = re.split(r"(?m)^      - ", self.jobs["sign"])
        self.assertEqual(1, sum("secrets." in step for step in steps))

    def test_what_google_requires(self):
        """Google's sign-in is set up with these exact values, so a change here would lock the workflow out."""
        environments = {name: re.findall(r"(?m)^    environment: (.*)$", job) for name, job in self.jobs.items()}
        self.assertEqual({"check": [], "test": [], "rehearse": [], "sign": ["android-signing"], "publish": ["play-internal"]}, environments)
        self.assertEqual(["publish"], [name for name, job in self.jobs.items() if "google-github-actions/auth@" in job])
        guide = (ROOT / "docs/ANDROID_RELEASES.md").read_text(encoding="utf-8")
        for condition in ("assertion.environment == 'play-internal'", "assertion.event_name == 'push'",
                          "assertion.ref.startsWith('refs/tags/android-v')", "/.github/workflows/android-internal.yml@refs/tags/android-v')"):
            self.assertIn(condition, guide)

    def test_rehearsal_has_nothing_to_publish_with(self):
        for word in ("environment:", "secrets.", "vars.", "id-token", "upload-artifact", "google", "release.py publish", "release.py sign"):
            self.assertNotIn(word, self.jobs["rehearse"])

    def test_pinned_actions_and_safe_checkout(self):
        uses = re.findall(r"uses: (\S+)(.*)", self.text + self.action)
        for name, comment in uses:
            if not name.startswith("./"):
                self.assertRegex(name, r"^[\w/-]+@[0-9a-f]{40}$")
                self.assertRegex(comment, r"^ # v\d+\.\d+\.\d+$")
        self.assertEqual(self.text.count("actions/checkout@"), self.text.count("persist-credentials: false"))
        self.assertEqual(self.text.count("actions/checkout@"), self.text.count("ref: ${{ github.sha }}"))
        # Expressions reach the shell only as environment variables.
        for script in re.findall(r"(?m)^( +)(?:- )?run: (.*(?:\n\1  .*)*)", self.text + self.action):
            self.assertNotIn("${{", script[1])

    def test_bounds(self):
        self.assertIn("cancel-in-progress: false", self.head)
        for name, job in self.jobs.items():
            self.assertRegex(job, r"timeout-minutes: \d+", name)
            self.assertIn("runs-on: ubuntu-24.04", job)

    def test_station_workflows_ignore_android_tags(self):
        self.assertIn("tags: ['station-v*']", self.files["release.yml"])
        for name, text in self.files.items():
            if name != "android-internal.yml":
                self.assertNotIn("android-v", text, name)
                self.assertEqual(name == "release.yml", bool(re.search(r"(?m)^ +tags:", text)), name)


if __name__ == "__main__":
    unittest.main()
