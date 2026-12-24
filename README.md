# FileFerry for Kestra

Share a file from Kestra internal storage and pass a temporary download link to the next task. Check storage and download credits before delivering reports, exports or build artifacts.

[Download the JAR](https://github.com/mikando/kestra-plugin-fileferry/releases/latest) · [Sales report flow](examples/share-sales-report.yml) · [File upload flow](examples/share-file.yml)

## Install

Tested on Kestra Open Source 2.1.2 with Java 25. Copy `kestra-plugin-fileferry-1.0.0.jar` from the release to your Kestra plugins directory, usually `/app/plugins` in Docker. Install the same version on all relevant Kestra services, including workers, and restart them.

In a [FileFerry client](https://fileferry.tinysmartapps.com/), sign in and select **Settings → Upload token → Copy upload token**. Store it in [Kestra secrets](https://kestra.io/docs/concepts/secret) as `FILEFERRY_TOKEN`. Use the same FileFerry account to manage shares and credits.

## Share a report

The [sales report example](examples/share-sales-report.yml) checks credits, writes a small CSV and shares it for one day. To select an existing file instead, run [share_file](examples/share-file.yml) with a file and its download name. Both examples return `downloadUrl` under **Outputs**.

```yaml
id: share_report
namespace: company.team

inputs:
  - id: report
    type: FILE

tasks:
  - id: share
    type: com.tinysmartapps.kestra.fileferry.ShareFile
    uploadToken: "{{ secret('FILEFERRY_TOKEN') }}"
    from: "{{ inputs.report }}"
    fileName: sales-report.csv
    keepForDays: 1

outputs:
  - id: downloadUrl
    type: STRING
    value: "{{ outputs.share.downloadUrl }}"
```

### ShareFile

| Property | Description |
| --- | --- |
| `uploadToken` | Required FileFerry credential. Use a Kestra secret. |
| `from` | Required internal storage URI from a FILE input or a previous task. |
| `fileName` | Optional download name including the extension. Defaults to the last segment of the storage URI. |
| `keepForDays` | Whole number between 1 and 365. Defaults to 1. |
| `password` | Optional recipient password. Use a different secret, such as `"{{ secret('FILEFERRY_DOWNLOAD_PASSWORD') }}"`. Blank values are omitted. |
| `directDownload` | Defaults to false. Set to true to skip the branded download page. Password protection still applies. |
| `logoUrl` | Optional public HTTPS image URL. |

Task outputs are `downloadUrl`, `fileName`, `fileSize` (bytes) and `keepForDays`. Reference the link in another task with `{{ outputs.share.downloadUrl }}`. Each successful upload creates a new share. Check existing shares before retrying a timed-out execution.

### GetCredits

```yaml
- id: credits
  type: com.tinysmartapps.kestra.fileferry.GetCredits
  uploadToken: "{{ secret('FILEFERRY_TOKEN') }}"
```

- `remainingStorageByteDays` measures bytes multiplied by days. Keeping a 1,000-byte file for three days uses 3,000 byte-days.
- `remainingBandwidthBytes` measures available download traffic in bytes.

Both task outputs are 64-bit integers. The example exposes them as strings at the flow level to avoid the 32-bit limit of Kestra's INT output type.

## Data handling

Allow outbound HTTPS to `gateway.ephemeral-files.appcache.net` and FileFerry upload hosts under `*.ephemeral-files.appcache.net`. Only the gateway receives the account token, reservation metadata and optional password. The task streams the file in 4 MiB parts with a separate upload credential and verifies SHA-256 before publishing. It accepts only Kestra storage inputs and disables redirects.

Anyone with an unprotected link can access the file until it expires. Restrict access to execution history and outputs, avoid logging links and deliver passwords separately. Share only files authorized for external delivery.

## Local development

Build and run the offline unit tests with JDK 25. The first build downloads Gradle and dependencies.

```sh
./gradlew clean build
```

On Windows use `.\gradlew.bat clean build`. Alternatively, build with Docker from the repository root.

```sh
docker run --rm -v "${PWD}:/work" -v fileferry-kestra-gradle:/root/.gradle -w /work eclipse-temurin:25-jdk sh ./gradlew --no-daemon clean build
```

The JAR is under `build/libs`. The included Compose project runs an isolated local server with only this plugin and Kestra's built-in tasks. Set `KESTRA_PASSWORD` to a strong local password and `SECRET_FILEFERRY_TOKEN` to the Base64-encoded upload token in your shell or a private environment file. For example, in Bash with a raw upload token file outside the repository:

```bash
export KESTRA_PASSWORD="$(openssl rand -hex 20)Aa1"
export SECRET_FILEFERRY_TOKEN="$(tr -d '\r\n' < /path/to/token.txt | base64 | tr -d '\r\n')"
docker compose up -d
```

Open [Kestra](http://127.0.0.1:8099) and sign in as `developer@example.com` with your local password. The example flows load under `fileferry.examples`. Triggering an upload uses real FileFerry credits. Base64 is reversible. Only use these environment variables in a trusted local environment. Recreate the service after changing secrets.

Run `docker compose down` to stop and remove the local instance. Treat local execution history as disposable. Removing the container does not revoke existing FileFerry links.

## License

[Apache License 2.0](LICENSE)
