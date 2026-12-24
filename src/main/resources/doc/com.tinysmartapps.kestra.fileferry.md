Share a file from Kestra internal storage through a temporary FileFerry link.

## Connect

In a [FileFerry client](https://fileferry.tinysmartapps.com/), open **Settings → Upload token → Copy upload token**. Store it in Kestra as `FILEFERRY_TOKEN`. Use the same FileFerry account to manage credits and shares.

## Tasks

- **GetCredits** reads available storage in byte-days and remaining download traffic in bytes.
- **ShareFile** uploads a single file in 4 MiB parts, compares the SHA-256 digest and returns a temporary download URL. The link lasts one day by default.

Treat the returned URL as sensitive. Set a separate download password when required and send it to the recipient separately. Re-running ShareFile creates another share and consumes credits.
