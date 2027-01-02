# Release the app to Google Play

Pushing a tag such as `android-v2.0.1` releases that commit to **Google Play's internal testing
track**, and nowhere else. [GitHub](../.github/workflows/android-internal.yml) tests, builds, signs,
checks and publishes it. Testers who have opted in get the update from Google Play.

- [Set it up, once](#set-it-up-once)
- [Rehearse](#rehearse)
- [Release](#release)
- [When something goes wrong](#when-something-goes-wrong)
- [What protects it](#what-protects-it)

Commands are PowerShell, run from the repository's folder. Never paste a password, a key or a token
into a chat, an issue or a commit.

## How a run goes

| Job | Does | Can reach |
| --- | --- | --- |
| **Check the source** | Refuses anything but a new `android-vX.Y.Z` tag on `main`; works out the version | Nothing |
| **Test** | Tests these tools, the station and the app; lints the debug and release app | Nothing |
| **Build and sign** | Builds the bundle, signs it with the upload key, and checks it | The upload key, in one step |
| **Publish to internal testing** | Checks the tag and the bundle again, then publishes | Google Play, for 30 minutes |
| **Rehearse without publishing** | Only after **Run workflow**: builds, signs with a throwaway key, and checks | Nothing |

- **Version name:** the numbers in the tag. `android-v2.0.1` makes `2.0.1`, in the app and in the station inside
  it. Local builds use the one in `android/app/build.gradle.kts`.
- **Version code:** the number of Git commits up to the tag. It is never raised by itself, so **every release
  needs a commit that is newer than the last released one**.

## Set it up, once

You need the [GitHub CLI](https://cli.github.com/), signed in with `gh auth login`, and the
[Google Cloud CLI](https://cloud.google.com/sdk/docs/install), signed in with `gcloud auth login`.

Do the steps in this order. **Create the environments before any `android-v*` tag exists:** GitHub
makes a missing one by itself, without protection.

### 1. Limit who can make the tags

On GitHub: **Settings > Rules > Rulesets > New ruleset > New tag ruleset**.

| Setting | Value |
| --- | --- |
| Ruleset name | `Android releases` |
| Enforcement status | **Active** |
| Bypass list | **Repository admin**, and nobody who shouldn't release |
| Target tags | **Include by pattern**: `android-v*` |
| Rules | **Restrict creations**, **Restrict updates**, **Restrict deletions**, **Block force pushes** |

This matters more than any check in the workflow. A tag carries its own copy of the workflow, so
whoever can push an `android-v*` tag can change what runs with the secrets.

### 2. Create the two environments

On GitHub: **Settings > Environments > New environment**, once for each name:

- `android-signing`
- `play-internal`

In **each** of them:

1. Under **Deployment branches and tags**, choose **Selected branches and tags**.
2. **Add deployment branch or tag rule**, with **Ref type: Tag** and the pattern `android-v*`. Add no branch.
3. Clear **Allow administrators to bypass configured protection rules**, and save.

Check both. Each must list only `android-v*` with the type `tag`:

```powershell
gh api repos/castab/madres-order-pad-android/environments/android-signing/deployment-branch-policies --jq '.branch_policies[] | [.name, .type]'
```

```powershell
gh api repos/castab/madres-order-pad-android/environments/play-internal/deployment-branch-policies --jq '.branch_policies[] | [.name, .type]'
```

**Approval by hand is optional.** As set up here, a tag goes all the way by itself. To be asked first,
add yourself under **Required reviewers** of `play-internal`, and leave **Prevent self-review** off if
you are the only one. Approve within a day, because the signed bundle is kept no longer. A run that waits for you
also holds up later releases.

### 3. Give GitHub the upload key

Export **only this app's key**, with a new password that is used nowhere else, as
[the README describes](../README.md#export-one-apps-key). That makes
`%USERPROFILE%\.android\keystores\madres-order-pad-upload.p12`. Never upload `supernet-tech.p12` or use its
password here.

The list must show one entry, `madres-order-pad-upload`. `keytool` asks for the new password:

```powershell
$exported = Join-Path $env:USERPROFILE '.android\keystores\madres-order-pad-upload.p12'
& "$env:JAVA_HOME\bin\keytool.exe" -list -v -keystore $exported
```

**Compare its SHA-256 with Google's.** In Play Console, open the app, then **Test and release > App
integrity > Play app signing** (or search the Console for "app signing"). The page shows two certificates:

| On the page | Is it this one? |
| --- | --- |
| **App signing key certificate** | No. Google signs with it what devices get |
| **Upload key certificate** | **Yes.** Its SHA-256 must equal the one that `keytool` shows |

If they differ, stop: this isn't the key that Google expects.

Store the key. It goes straight from the file to GitHub, which encrypts it:

```powershell
$exported = Join-Path $env:USERPROFILE '.android\keystores\madres-order-pad-upload.p12'
[Convert]::ToBase64String([IO.File]::ReadAllBytes($exported)) | gh secret set ORDERPAD_KEYSTORE_BASE64 --repo castab/madres-order-pad-android --env android-signing
```

Store its password, which this asks for and doesn't show:

```powershell
gh secret set ORDERPAD_KEYSTORE_PASSWORD --repo castab/madres-order-pad-android --env android-signing
```

Store the fingerprint **copied from Play Console**, not from `keytool`, so that the two are compared on
every release. It isn't secret, and colons are fine:

```powershell
gh variable set ORDERPAD_UPLOAD_CERT_SHA256 --repo castab/madres-order-pad-android --env android-signing --body 'PASTE-THE-UPLOAD-KEY-SHA-256-HERE'
```

Keep the exported file as safe as the master keystore, or delete it: it can be exported again.

### 4. Let GitHub sign in to Google

No Google key is stored anywhere. GitHub proves to Google which workflow is running, and gets a login that
lasts for minutes.

Fill in the first line with a Google Cloud project of yours (or make one with
`gcloud projects create`). The other names can stay. **Keep this PowerShell window for the whole step:**

```powershell
$projectId = 'YOUR-PROJECT-ID'
$pool = 'github-android'
$provider = 'madres-order-pad'
$accountName = 'orderpad-play-internal'
$account = "$accountName@$projectId.iam.gserviceaccount.com"
$projectNumber = gcloud projects describe $projectId --format='value(projectNumber)'
$projectNumber
```

It must print a number. Turn on the services that this needs:

```powershell
gcloud services enable androidpublisher.googleapis.com iam.googleapis.com iamcredentials.googleapis.com sts.googleapis.com cloudresourcemanager.googleapis.com --project=$projectId
```

Create the service account. It gets **no role in the project**:

```powershell
gcloud iam service-accounts create $accountName --project=$projectId --display-name='Order Pad internal testing'
```

Create the pool, for this purpose alone:

```powershell
gcloud iam workload-identity-pools create $pool --project=$projectId --location=global --display-name='GitHub Android releases'
```

Create the provider. Its condition lets in only this repository and owner, by their permanent numbers, and only this
workflow, started by pushing an Android tag, in the publishing environment:

```powershell
$mapping = @(
    'google.subject=assertion.sub'
    'attribute.repository_id=assertion.repository_id'
    'attribute.repository_owner_id=assertion.repository_owner_id'
    'attribute.event_name=assertion.event_name'
    'attribute.ref=assertion.ref'
    'attribute.ref_type=assertion.ref_type'
    'attribute.workflow_ref=assertion.workflow_ref'
    'attribute.environment=assertion.environment'
    'attribute.runner_environment=assertion.runner_environment'
) -join ','
$condition = @(
    "assertion.repository_id == '1511757358'"
    "assertion.repository_owner_id == '32408642'"
    "assertion.event_name == 'push'"
    "assertion.ref_type == 'tag'"
    "assertion.ref.startsWith('refs/tags/android-v')"
    "assertion.workflow_ref.startsWith('castab/madres-order-pad-android/.github/workflows/android-internal.yml@refs/tags/android-v')"
    "assertion.environment == 'play-internal'"
    "assertion.runner_environment == 'github-hosted'"
) -join ' && '
gcloud iam workload-identity-pools providers create-oidc $provider --project=$projectId --location=global --workload-identity-pool=$pool --display-name='Madres Order Pad' --issuer-uri='https://token.actions.githubusercontent.com' "--attribute-mapping=$mapping" "--attribute-condition=$condition"
```

Both numbers are public. To check them yourself:

```powershell
gh api repos/castab/madres-order-pad-android --jq '[.id, .owner.id]'
```

Let that identity, and nothing else, act as the service account:

```powershell
$member = "principalSet://iam.googleapis.com/projects/$projectNumber/locations/global/workloadIdentityPools/$pool/attribute.repository_id/1511757358"
gcloud iam service-accounts add-iam-policy-binding $account --project=$projectId --role=roles/iam.workloadIdentityUser "--member=$member"
```

Check what Google stored. All eight conditions must be there, and the one binding:

```powershell
gcloud iam workload-identity-pools providers describe $provider --project=$projectId --location=global --workload-identity-pool=$pool --format='value(attributeCondition)'
```

```powershell
gcloud iam service-accounts get-iam-policy $account --project=$projectId
```

Tell GitHub the two names. Neither is secret:

```powershell
gh variable set GCP_WORKLOAD_IDENTITY_PROVIDER --repo castab/madres-order-pad-android --env play-internal --body "projects/$projectNumber/locations/global/workloadIdentityPools/$pool/providers/$provider"
```

```powershell
gh variable set GCP_SERVICE_ACCOUNT --repo castab/madres-order-pad-android --env play-internal --body $account
```

GitHub puts this repository's permanent numbers in the token's subject too, so the subject doesn't look like
the one in older guides. The condition above doesn't depend on it.

### 5. Let the service account release to testing

In Play Console: **Users and permissions > Invite new users**. Give the service account's email
address, which `$account` prints. Then:

1. Leave every **Account permission** off, **Admin** above all.
2. Under **App permissions**, add only **Madres Order Pad** (`com.madrestacoshop.orderpad`).
3. Tick **View app information (read-only)** and **Release apps to testing tracks**. Nothing else: no production,
   financial data, orders, store presence, or **Manage testing tracks and edit tester lists**.
4. Send the invitation. A service account doesn't have to accept it. The rights may take a while to work.

**Google has no permission for internal testing alone.** This one also covers closed and open testing, and
unpublishing an app that is only on a testing track. It doesn't allow production. What keeps
releases on the internal track is this repository: [`play.py`](../android/tools/release/play.py) writes to no other track, and the steps
above let only this workflow use the account.

### 6. Confirm the internal testing track

Google's own guide calls this track `qa`, and other tools call it `internal`. A wrong guess could publish to
other people, so the workflow never guesses. It publishes only if Play lists exactly one of the two names, that
track already has a finished release, and the variable `PLAY_INTERNAL_TRACK` names it.

**Leave the variable unset for now.** The first tagged run then signs in to Google, lists the tracks and stops
before sending anything, which also proves that the sign-in works. [Your first release](#your-first-release)
continues from there. The list of tracks and their releases is then on the run's page, which is public.

**Or look at it now, from this computer.** This proves the permissions in Play Console, but not
GitHub's sign-in. It needs Python 3.11 or newer, and the right to act as the service account for a moment:

```powershell
$me = gcloud config get-value account
gcloud iam service-accounts add-iam-policy-binding $account --project=$projectId --role=roles/iam.serviceAccountTokenCreator "--member=user:$me"
```

After a minute or two:

```powershell
$env:PLAY_ACCESS_TOKEN = gcloud auth print-access-token --impersonate-service-account=$account --scopes=https://www.googleapis.com/auth/androidpublisher
python android\tools\release\release.py inspect
Remove-Item Env:PLAY_ACCESS_TOKEN
```

It opens an empty edit, reads, and discards it, so nothing changes. Don't run it during a release, whose own edit it
would cancel. Take the right away again:

```powershell
gcloud iam service-accounts remove-iam-policy-binding $account --project=$projectId --role=roles/iam.serviceAccountTokenCreator "--member=user:$me"
```

**To read the list:** in Play Console, open **Test and release > Testing > Internal testing** and note the
active release's name and version code. In the list, `internal` or `qa` must have that same release. Then set the name that is in the list:

```powershell
gh variable set PLAY_INTERNAL_TRACK --repo castab/madres-order-pad-android --env play-internal --body 'internal'
```

If the list has both names, or neither, don't set it: the workflow refuses, and needs a change first.

### Everything that is stored

| Environment | Name | Kind | Comes from |
| --- | --- | --- | --- |
| `android-signing` | `ORDERPAD_KEYSTORE_BASE64` | Secret | The exported `madres-order-pad-upload.p12` |
| `android-signing` | `ORDERPAD_KEYSTORE_PASSWORD` | Secret | That file's own password. It opens both the keystore and the key |
| `android-signing` | `ORDERPAD_UPLOAD_CERT_SHA256` | Variable | Play Console, **Upload key certificate** |
| `play-internal` | `GCP_WORKLOAD_IDENTITY_PROVIDER` | Variable | Step 4 |
| `play-internal` | `GCP_SERVICE_ACCOUNT` | Variable | Step 4 |
| `play-internal` | `PLAY_INTERNAL_TRACK` | Variable | Step 6: `internal` or `qa` |

To see that the names are there, but no secret's value:

```powershell
gh secret list --repo castab/madres-order-pad-android --env android-signing
```

```powershell
gh variable list --repo castab/madres-order-pad-android --env play-internal
```

Put none of them at the level of the repository, where every workflow could read them.

## Rehearse

A rehearsal does everything except publish, with a key that it makes and throws away. It needs none of the
setup above, only this workflow on `main`. On GitHub: **Actions > Android internal release > Run workflow**, on `main`. Or:

```powershell
gh workflow run android-internal.yml --repo castab/madres-order-pad-android --ref main
```

On the run's page, the jobs **Check the source**, **Test** and **Rehearse without publishing** must be green, and
the other two skipped. The summary says **Bundle verified**, with version 0.0.0, the version code that a release
of this commit would get, and the throwaway key's fingerprint. The bundle isn't kept.

Running a rehearsal again is still a rehearsal. There is no setting that makes it publish.

## Release

### Before the tag

Don't change the app in Play Console during a release: Google then discards the release in progress.

```powershell
git fetch origin main --tags
git log -1 --oneline origin/main
git rev-list --count origin/main
```

The last number is the version code. It must be **higher than every code that Google Play has**, on any track: see
**Test and release > App bundle explorer** in Play Console.

- **The same code was released:** merge at least one newer commit first.
- **Play has a higher code,** from an upload by hand: the count has to pass it. Merge more commits, or add
  empty ones on `main` with `git commit --allow-empty -m "Raise the version code"`. If it is far higher, add a
  fixed number to the commit count for good, in both `android/app/build.gradle.kts` (`commitCount`) and
  `android/tools/release/release.py` (`check_source`). The workflow refuses a bundle when the two differ.
- Rewriting `main` lowers the count. Don't.

### Tag it

> **These two commands make a real release.** The second one sends version 2.0.1 to the testers.

```powershell
git tag -a android-v2.0.1 -m "Madres Order Pad 2.0.1" origin/main
```

```powershell
git push origin refs/tags/android-v2.0.1
```

Push that tag alone, never `--tags`. GitHub starts no run when more than three tags arrive at once. The tag has to be
exactly `android-v` and three numbers, without extra zeros or a suffix.

### Your first release

With `PLAY_INTERNAL_TRACK` unset, the last job stops with "isn't confirmed yet" and a list of the tracks.
Nothing was sent. [Compare the list and set the variable](#6-confirm-the-internal-testing-track), then choose
**Re-run jobs > Re-run failed jobs** on the run's page. This time it publishes.

### After it

1. The summary says **On Google Play's internal testing track**, with the package, tag, commit, version, the bundle's
   SHA-256 and the track. This means that Google's API lists the release. It doesn't prove that a device can get it yet.
2. In Play Console, **Internal testing** shows the release, such as `2.0.1 (66)`, as available to testers.
3. On a tester's device, open the app's page in Google Play and choose **Update**. It can take a while to be
   offered. Then **Order tools** shows "Version 2.0.1 (build 66)". The sign-in, the order in progress and a
   station's saved orders must still be there.

**Never uninstall the app to get an update:** that erases its sign-in, the order in progress and, if the
device is its own station, **all of its orders**. An app installed by USB has another signer, so Google Play
can't update it. [Moving one over](../README.md#install-and-update-the-app) is a separate decision.

## When something goes wrong

A release can't be taken back from a device, and Android refuses a lower code. **Fix the problem, or revert it, on
`main`, and release the next version,** such as `android-v2.0.2`. Don't move or reuse a tag.

| What you see | What to do |
| --- | --- |
| A test or lint fails | Nothing was signed. Fix it on `main` and use a new tag |
| A download or a runner failed | **Re-run failed jobs** |
| **The tag was moved**, or **isn't on main** | Use a new version on a commit of `main` |
| A name is **missing** | Set it as in [the table](#everything-that-is-stored), then **Re-run failed jobs** |
| **Has another certificate** | The key or the fingerprint is wrong. Compare both with the **Upload key certificate** again |
| The step **google-github-actions/auth** fails | The provider's condition, the binding or a name in step 4. A new binding takes a few minutes to work |
| **PERMISSION_DENIED** or **HTTP 403** | The permissions in step 5, or the Play Developer API isn't on in the project |
| **Already has version code**, or **is lower than** | Release a newer commit |
| **Has an unfinished release** | Finish or discard the draft in Play Console, then **Re-run failed jobs** |
| **Changes are in review** | Wait for Google, then **Re-run failed jobs**. The workflow never cancels a review |
| **Isn't confirmed** | The commit was sent, but its result is unknown. Look at **Internal testing** in Play Console, then **Re-run failed jobs**. That looks first, and says **Already live** if it worked |
| **Already live with another bundle** | The code is taken by a different build, such as after **Re-run all jobs**. Compare the SHA-256 in both summaries, and release a newer commit if in doubt |
| The signed bundle can't be downloaded | It is kept for a day. Use **Re-run all jobs**, if the release isn't live |

**Several tags at once:** one release runs at a time, and a newer one never stops it. GitHub keeps
only the newest that waits and cancels an older one that is waiting. Usually that is fine, since the newer commit has it all. An
older tag can't be published after a newer one, as its code is lower.

**If the upload key may have leaked:** delete the secret `ORDERPAD_KEYSTORE_BASE64`, then ask Google
to reset the upload key on the **Play app signing** page. **To stop all publishing at once,** remove the service
account from **Users and permissions** in Play Console.

## What protects it

- **The signing key** is a file only during one step, in a folder that only the runner's user can read, and
  is deleted whether or not that step works. Tests run on another machine. The job that talks to Google never has the key, and the job with the key can't sign in to Google.
- **The bundle** is checked before it leaves: every file signed, by the expected certificate alone; the package, version,
  both processors and the privacy policy inside; not debuggable. Its SHA-256 is compared when it
  arrives for publishing, and again with what Google says it received.
- **The signed bundle is downloadable for a day.** The repository is public, so anyone signed in to GitHub can get it
  from the run's page. It holds no secret: it is the same app that testers get, and can't be used to sign another. It never becomes a GitHub Release, so the latest release stays Order Pad Station's.
- **The tag** is looked up again right before the edit is opened, and right before it is committed.
- **A commit is sent once.** If its answer is lost, the workflow reads Google Play to find out, and fails if it can't tell.

The tools are in [`android/tools/release`](../android/tools/release). Their tests use throwaway keys and a pretend Google Play, and take about half a minute.
From the `android` folder:

```powershell
python tools\release\test_release.py
```
