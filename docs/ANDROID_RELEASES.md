# Release Madres Order Pad to internal testers

Use this guide for the configured [Android internal release workflow](../.github/workflows/android-internal.yml).
It publishes `com.madrestacoshop.orderpad` to the Google Play **internal** track.
[Order Pad Station releases](DEVELOPMENT.md#publish-a-station-release) use a separate workflow.

| To do this | Start here | Result |
| --- | --- | --- |
| Check the build without publishing | [Rehearse](#rehearse) | Tests and a verified disposable build |
| Send a new version to testers | [Release](#release) | A Google Play update |
| Recover an interrupted release | [Troubleshoot](#troubleshoot) | A retry of the same release when safe |

## Rehearse

In [GitHub Actions](https://github.com/castab/madres-order-pad-android/actions/workflows/android-internal.yml),
choose **Run workflow**, select `main` and run it. Expect **Check the source**,
**Test** and **Rehearse without publishing** to pass. The release jobs stay skipped.
A rehearsal cannot check Play permissions or publish an update.

## Release

### 1. Check the commit and version

Run in PowerShell from the repository root with a full Git checkout.

```powershell
git fetch origin main --tags
git log -1 --oneline origin/main
git rev-list --count origin/main
git tag --list 'android-v*' --sort=-version:refname
```

- Confirm the intended changes are on `origin/main`. Review the commit before tagging.
- The **version code** is the commit count above. It must exceed every version
  code already uploaded to Play, including other tracks. Check **App bundle explorer**
  in Play Console. A different tag on the same commit reuses the code.
- Choose a new **version name** in `MAJOR.MINOR.PATCH` form. Use three decimal
  numbers without suffixes or leading zeros. The tag supplies this name to both the
  Android app and the station built into it.
- Check for a release already running and finish any pending Play Console edits.
  Avoid editing the app in Play Console until the run finishes.

### 2. Create and inspect one tag

Replace the example version with the one you chose. Run each command only if the
previous command succeeded.

```powershell
$version = '2.0.2'
$tag = "android-v$version"
git tag -a $tag -m "Madres Order Pad $version" origin/main
git show --no-patch $tag
```

Check that the tag points to the commit you reviewed. **Pushing this tag starts a
real release.** Push just this tag, once.

```powershell
git push origin "refs/tags/$tag"
```

### 3. Confirm delivery

1. Open the [workflow run](https://github.com/castab/madres-order-pad-android/actions/workflows/android-internal.yml)
   for that tag. Expect **Check the source**, **Test**, **Build and sign** and
   **Publish to internal testing** to pass. The rehearsal is skipped.
2. In the run summary, match the package, commit, version name and code. Confirm
   the track is `internal`. **Published** means the workflow found the release on
   Play after committing it. **Already live** means it verified the same bundle
   was there on a retry.
3. In Play Console, check **Testing → Internal testing** for the new version.
   Check one enrolled Android device for the update and open the app after installing.
   Store availability can lag behind API confirmation.

The workflow keeps the bundle as a GitHub Actions artifact for **one day**. People
signed in to GitHub can download it from this public repository. The Google Play
listing stays restricted to testers. Keep the latest GitHub Release reserved for
Order Pad Station.

## Troubleshoot

Open the failed job and identify the first failing step. If the release may have
reached Play, check the track before retrying. Keep the original tag in place.

| Symptom | Next action |
| --- | --- |
| Source check refuses a tag or commit | Review the tag format and commit ancestry. Release a corrected commit with a new version. Never move a published tag. |
| Test or lint failure | Reproduce it [locally](DEVELOPMENT.md#build-test-and-lint). Merge the fix and tag a new version. |
| Runner or download interrupted | Choose **Re-run jobs → Re-run failed jobs** on the original run. |
| Build reports missing settings or a certificate mismatch | Stop and have the maintainer check the protected build environment. Keep credentials out of logs and issues. |
| Google authentication rejects the audience | Check the full provider name against Google Cloud, including the numeric project number and exact provider ID. See [Publishing access](#publishing-access). |
| Play returns HTTP 403 | Check the Android Publisher API and the service account's testing permissions for this app. |
| Internal track unconfirmed | Compare the run's track list with the current release name and code in Play Console. Only continue if they identify the same internal track. |
| Play already has this code or a higher one | If the same build is live, stop. Otherwise release a newer commit with a higher code. |
| Unfinished release or changes in review | Resolve the draft or wait for review to finish. Retry the failed job. |
| Commit outcome uncertain | Compare the version and bundle digest with Play. Retry failed jobs to recheck the original bundle. A different digest requires investigation. |
| Bundle artifact expired | Confirm the version is absent from Play before rerunning all jobs. Rebuilding can change the digest. |

## Publishing access

The `android-v*` tag rules limit who can create release tags and prevent moving or
deleting them. Both protected environments admit only matching tags. The build runs
in `android-signing`. Only the `play-internal` job requests a Google identity.
It checks the downloaded bundle against the build's SHA-256 before contacting Play.

The publishing job reads `GCP_WORKLOAD_IDENTITY_PROVIDER`, `GCP_SERVICE_ACCOUNT` and
`PLAY_INTERNAL_TRACK` from `play-internal`. This app's confirmed track is `internal`.

If Google rejects the job, verify the repository and owner IDs and inspect the
claims below. These are diagnostic checks. Keep the provider's exact workflow
reference check bound to the pushed tag.

| Check | Expected claim or prefix |
| --- | --- |
| Publishing environment | `assertion.environment == 'play-internal'` |
| Push event | `assertion.event_name == 'push'` |
| Tag | `assertion.ref_type == 'tag'` |
| Release prefix | `assertion.ref.startsWith('refs/tags/android-v')` |
| Workflow prefix | `assertion.workflow_ref.startsWith('castab/madres-order-pad-android/.github/workflows/android-internal.yml@refs/tags/android-v')` |
| Hosted runner | `assertion.runner_environment == 'github-hosted'` |

[Back to the project](../README.md)
