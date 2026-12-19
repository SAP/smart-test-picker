# Verifying and staging a release

The release workflow uses Gradle's existing publications and the Vanniktech Maven
Publish base plugin. There is no custom upload client. Upload and publication are
separate: the workflow never requests automatic publication.

## Test on a pull request

Open a PR against main. **Verify and stage release** runs the build and tests on
Java 17 and 21 and stages all publications in a local Maven repository. Download
that repository and the test reports from the Actions artifacts. Every PR update
repeats these checks; merging first is not necessary.

PR jobs do not use the release environment, signing secrets or Central token and
never upload to Central. The existing bundle integration test uses a disposable
key. A successful PR run does not verify the real release key or Central access.
Maven 3.9.x and GnuPG must be available on the runner for the integration tests.

## GitHub setup

Create the **maven-central** environment, allow only main, require reviewer
approval and disable administrator bypass. Add these environment secrets:

| Secret | Value |
| --- | --- |
| `STP_SIGNING_KEY` | Complete ASCII-armored private release PGP key |
| `STP_SIGNING_PASSWORD` | That key's passphrase |
| `CENTRAL_TOKEN_USERNAME` | Central Portal token username |
| `CENTRAL_TOKEN_PASSWORD` | Central Portal token password, not the account password |

Previously configured `STP_SIGNING_PUBLIC_KEY` and `STP_SIGNING_FINGERPRINT` variables
are not needed by this workflow; they may remain. The public key must still be
available for Central to verify signatures. The Portal account needs namespace
rights covering `com.sap.oss.smart-test-picker`; GitHub access does not grant them.

## Rehearse, then upload

1. Merge the reviewed workflow and a release-version change to main. The workflow
   uses the committed `stpVersion`; it does not change it. SNAPSHOT bundles and
   uploads are refused.
2. Select **Actions > Verify and stage release > Run workflow**, choose main and
   leave **upload** unchecked. After tests and environment approval, Gradle builds
   a signed local bundle. No Central token is used.
3. Inspect the bundle, its checksum and the test results. Run again with **upload**
   checked only when ready to stage a candidate.
4. Open [Central Deployments](https://central.sonatype.com/publishing/deployments).
   Wait for validation and inspect the deployment before choosing **Publish**.
   Choose **Drop** if it is wrong. The plugin's manual mode does not wait for
   validation, so a green upload job is not a successful Central validation.

The upload command is `./gradlew -PcentralUpload=true publishToMavenCentral`.
Normal builds and local publication do not enable Central upload. The base plugin
preserves the existing plugin marker, Maven plugin and shaded agent/CLI artifacts.
Version 0.35.0 is pinned because it supports the repository's Gradle 8.14 wrapper;
newer publishing-plugin versions require Gradle 9.

The plugin packages the same publications into its own upload ZIP under
`build/publish/`; the earlier `centralBundle` ZIP is a local rehearsal artifact.
Both are retained. The workflow does not download and smoke-test the staged
deployment. Do not retry an uncertain upload blindly: inspect the Portal first
and drop any unwanted deployment. Published versions cannot be replaced.

Never use `publishAndReleaseToMavenCentral` for this manual-approval process.
Gradle Plugin Portal publication, remote tags and GitHub Releases are not part of
this workflow.

See the [publishing plugin documentation](https://vanniktech.github.io/gradle-maven-publish-plugin/central/)
and [Central requirements](https://central.sonatype.org/publish/requirements/).
