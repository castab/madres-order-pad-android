"""Puts one bundle on Google Play's internal testing track, and nothing else.

It uses the Android Publisher API directly, with the standard library alone:
https://developers.google.com/android-publisher/api-ref/rest/v3/edits

An "edit" is a draft of changes to the app that nobody sees until it is committed. Reads are
repeated after a passing fault. A write is never sent twice: when the answer to the commit is
lost, Play is read again to find out what happened.
"""
import hashlib
import http.client
import json
import re
import time
import urllib.parse
from dataclasses import dataclass

PACKAGE = "com.madrestacoshop.orderpad"
API = "https://androidpublisher.googleapis.com"
# The default internal testing track, for phones and tablets, is "qa" in Google's guide to tracks and
# "internal" in other places. An app has one or the other. No other track is ever written to.
INTERNAL_NAMES = ("internal", "qa")
COMMIT = {"changesInReviewBehavior": "ERROR_IF_IN_REVIEW"}


class Refused(Exception):
    """A reason not to publish, in words that are safe to show in a public log."""


class Rejected(Refused):
    """Google answered no, so the request changed nothing."""

    def __init__(self, what, status, reason):
        super().__init__(f"Google Play refused {what} (HTTP {status}{', ' + reason if reason else ''}).")
        self.status = status


class Unclear(Exception):
    """No usable answer came back, so the request may or may not have worked."""


@dataclass(frozen=True)
class Release:
    path: str
    sha256: str
    version_name: str
    version_code: int

    @property
    def name(self):
        return f"{self.version_name} ({self.version_code})"


def reason_of(body):
    """What an error body says, without showing anything in it that could be private."""
    try:
        error = json.loads(body)["error"]
        words = [error.get("status"), *(item.get("reason") for item in error.get("errors", []))]
        message = str(error.get("message", ""))
    except (ValueError, KeyError, TypeError, AttributeError):
        return ""
    words = [word for word in words if isinstance(word, str) and re.fullmatch(r"\w{1,60}", word)]
    message = re.sub(r"[^\x20-\x7e]+", " ", message)
    message = re.sub(r"\S*(://|@|ya29|eyJ)\S*", "[removed]", message)
    message = re.sub(r"(?i)\bbearer\b\s*\S*", "[removed]", message)
    message = re.sub(r"[\w+/=-]{32,}", "[removed]", message)[:240].strip()
    return ": ".join(part for part in (", ".join(dict.fromkeys(words)), message) if part)


class Play:
    def __init__(self, token, api=API, sleep=time.sleep, timeout=60, upload_timeout=300):
        if not re.fullmatch(r"[\x21-\x7e]+", token or ""):
            raise Refused("PLAY_ACCESS_TOKEN is missing or isn't a token.")
        self.token, self.sleep = token, sleep
        self.api = urllib.parse.urlsplit(api)
        self.timeout, self.upload_timeout = timeout, upload_timeout

    def send(self, what, method, path, query=None, body=None, file=None):
        """One request, sent once. Never follows a redirect, which would hand over the token."""
        secure = self.api.scheme == "https"
        connect = http.client.HTTPSConnection if secure else http.client.HTTPConnection
        connection = connect(self.api.netloc, timeout=self.upload_timeout if file else self.timeout)
        headers = {"Authorization": "Bearer " + self.token, "Accept": "application/json"}
        if file:
            file.seek(0, 2)
            headers |= {"Content-Type": "application/octet-stream", "Content-Length": str(file.tell())}
            file.seek(0)
        elif body is not None:
            headers["Content-Type"] = "application/json"
            body = json.dumps(body).encode()
        elif method == "POST":
            headers["Content-Length"] = "0"
        prefix = "/upload" if file else ""
        target = f"{prefix}/androidpublisher/v3/applications/{PACKAGE}/edits{path}"
        if query:
            target += "?" + urllib.parse.urlencode(query)
        try:
            connection.request(method, target, body=file or body, headers=headers)
            answer = connection.getresponse()
            status, content = answer.status, answer.read()
        except (OSError, http.client.HTTPException) as e:
            raise Unclear(f"No answer to {what} ({type(e).__name__}).") from None
        finally:
            connection.close()
        if status in (408, 500) or status > 500:
            raise Unclear(f"No clear answer to {what} (HTTP {status}).")
        if not 200 <= status < 300:
            raise Rejected(what, status, reason_of(content))
        if method == "DELETE":
            return {}
        try:
            result = json.loads(content)
            if not isinstance(result, dict):
                raise ValueError
            return result
        except ValueError:
            raise Unclear(f"The answer to {what} can't be read.") from None

    def read(self, what, path):
        for wait in (5, 15, None):
            try:
                return self.send(what, "GET", path)
            except Unclear:
                if wait is None:
                    raise
                self.sleep(wait)

    def open(self):
        edit = str(self.send("a new edit", "POST", "").get("id") or "")
        if not re.fullmatch(r"[\w-]+", edit):
            raise Refused("Google Play opened an edit without a usable ID.")
        return edit

    def discard(self, edit):
        """An edit that stays behind is harmless: it expires by itself, and a new one replaces it."""
        try:
            self.send("discarding the edit", "DELETE", f"/{edit}")
        except (Refused, Unclear):
            print("The unused edit couldn't be discarded. It changes nothing, and expires by itself.")

    def state(self, edit):
        tracks = self.read("the list of tracks", f"/{edit}/tracks").get("tracks", [])
        bundles = self.read("the list of bundles", f"/{edit}/bundles").get("bundles", [])
        apks = self.read("the list of APKs", f"/{edit}/apks").get("apks", [])
        try:
            return State(
                tracks={name_of(track): track.get("releases", []) for track in tracks},
                names=[name_of(track) for track in tracks],
                bundles={int(bundle["versionCode"]): str(bundle.get("sha256", "")).lower() for bundle in bundles},
                apks={int(apk["versionCode"]) for apk in apks},
            )
        except (KeyError, TypeError, ValueError, AttributeError):
            raise Refused("Google Play's lists aren't in the expected form.") from None

    def look(self):
        """What Play holds now. It opens an edit, reads, and discards it."""
        edit = self.open()
        try:
            return self.state(edit)
        finally:
            self.discard(edit)


def name_of(track):
    name = track["track"]
    if not isinstance(name, str) or not name:
        raise ValueError
    return name


def codes(release):
    return [int(code) for code in release.get("versionCodes", [])]


@dataclass
class State:
    tracks: dict
    names: list
    bundles: dict
    apks: set

    def describe(self):
        """Each track and its releases, as lines of Markdown."""
        plain = lambda text: re.sub(r"[^\w .():-]", "?", str(text))[:60]
        lines = []
        for name in self.names:
            held = [f"{plain(r.get('name', 'no name'))}, code {', '.join(map(str, codes(r))) or 'none'}, {plain(r.get('status'))}"
                    for r in self.tracks[name]]
            lines.append(f"- `{plain(name)}`: {'; '.join(held) or 'no release'}")
        return "\n".join(lines) or "- no tracks"

    def internal(self, confirmed):
        """The name of the internal testing track, only if there is no doubt about it."""
        found = [name for name in self.names if name in INTERNAL_NAMES]
        if len(found) != 1:
            problem = "no track" if not found else "more than one track"
            raise Refused(f"Google Play lists {problem} named {' or '.join(INTERNAL_NAMES)}, so the internal testing track isn't certain.")
        if not confirmed:
            raise Refused(
                "The internal testing track isn't confirmed yet, so nothing was changed. Compare the tracks below with "
                f"Play Console, then set the variable PLAY_INTERNAL_TRACK. Google calls it {found[0]} here.")
        if confirmed != found[0]:
            raise Refused(f"PLAY_INTERNAL_TRACK doesn't match Google Play, which has the track {found[0]}.")
        return found[0]

    def live(self, track, release):
        """Whether exactly this release is on the track. Fails if its code is there as anything else."""
        holders = [held for held in self.tracks[track] if release.version_code in codes(held)]
        if not holders:
            return False
        held = holders[0]
        if len(holders) > 1 or codes(held) != [release.version_code] or held.get("status") != "completed":
            raise Refused(f"Version code {release.version_code} is on the track, but not as one completed release. Look at it in Play Console.")
        known = self.bundles.get(release.version_code)
        if not known:
            raise Refused(f"Version code {release.version_code} is live, but Play doesn't say which bundle it is, so it can't be compared.")
        if known != release.sha256:
            raise Refused(
                f"Version code {release.version_code} is already live with another bundle (SHA-256 {known[:64]}). "
                "A code can't be used again: release a newer commit.")
        if held.get("name") != release.name:
            raise Refused(f"Version code {release.version_code} is already live under another release name.")
        return True

    def check_new(self, track, release):
        releases = self.tracks[track]
        if not releases:
            raise Refused("The internal testing track has no release, so it can't be recognized as the existing one.")
        if any(held.get("status") != "completed" for held in releases):
            raise Refused("The internal testing track has an unfinished release. Finish or discard it in Play Console first.")
        used = set(self.bundles) | self.apks
        for held in self.tracks.values():
            for one in held:
                used |= set(codes(one))
        if release.version_code in used:
            raise Refused(f"Google Play already has version code {release.version_code}, and a code can't be used again. Release a newer commit.")
        if release.version_code < max(used):
            raise Refused(f"Version code {release.version_code} is lower than {max(used)}, which Google Play already has. Release a newer commit.")


def publish(play, release, confirmed_track, confirm_source):
    """Returns how the release came to be live. Raises Refused or Unclear if it isn't known to be."""
    with open(release.path, "rb") as file:
        if hashlib.file_digest(file, "sha256").hexdigest() != release.sha256:
            raise Refused("The bundle isn't the one that was verified: its SHA-256 differs.")
        confirm_source()
        try:
            edit = play.open()
        except Unclear as e:
            raise Refused(f"{e} Nothing was published.") from None
        finished = False
        try:
            before = play.state(edit)
            try:
                track = before.internal(confirmed_track)
            except Refused as e:
                raise Refused(f"{e}\n\nTracks on Google Play:\n\n{before.describe()}") from None
            if before.live(track, release):
                return "Already live: the same bundle, so nothing was sent"
            before.check_new(track, release)

            uploaded = play.send("the upload", "POST", f"/{edit}/bundles", {"uploadType": "media"}, file=file)
            if uploaded.get("versionCode") != release.version_code:
                raise Refused("Google Play read another version code from the upload.")
            if str(uploaded.get("sha256", "")).lower() != release.sha256:
                raise Refused("Google Play received a bundle with another SHA-256.")

            wanted = {"name": release.name, "versionCodes": [str(release.version_code)], "status": "completed"}
            play.send("the new release", "PUT", f"/{edit}/tracks/{track}", body={"track": track, "releases": [wanted]})
            after = play.state(edit)
            others = {name: held for name, held in before.tracks.items() if name != track}
            if {name: held for name, held in after.tracks.items() if name != track} != others:
                raise Refused("Another track changed in the edit.")
            if len(after.tracks.get(track, [])) != 1 or not after.live(track, release):
                raise Refused("The edit doesn't hold exactly the new release.")
            play.send("the check of the edit", "POST", f"/{edit}:validate")

            confirm_source()
            # From here on the edit isn't discarded, except after a clear no: it may be live.
            finished = True
            try:
                committed = play.send("the commit", "POST", f"/{edit}:commit", COMMIT)
                how = "Published"
                if committed.get("id") != edit:
                    raise Unclear("The answer to the commit names another edit.")
            except Rejected as e:
                finished = False
                raise Refused(
                    f"{e} Nothing was published. If changes are in review, wait for Google or finish them in Play Console: "
                    "this never cancels a review.") from None
            except Unclear as e:
                print(f"{e} Reading Google Play again to find out. The commit isn't sent again.")
                how = "Published: the answer to the commit was lost, and reading Play again confirmed it"
        except Unclear as e:
            raise Refused(f"{e} Nothing was published.") from None
        finally:
            if not finished:
                play.discard(edit)
    settle(play, release, track)
    return how


def settle(play, release, track):
    """After a commit, waits until Play shows the release. Only reads, so it is safe to repeat."""
    last = "Google Play doesn't show the release."
    for wait in (5, 15, 30, 60):
        play.sleep(wait)
        try:
            if play.look().live(track, release):
                return
            last = "Google Play doesn't show the release."
        except (Rejected, Unclear) as e:
            last = str(e)
    raise Refused(
        f"The commit was sent, but it isn't confirmed. {last} It may still be live: look at Internal testing in Play Console. "
        "Running this job again is safe, since it looks at Play before sending anything.")
