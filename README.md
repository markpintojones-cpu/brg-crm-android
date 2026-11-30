# BRG CRM for Android

The BRG Service CRM as an Android app: the same screens as the web CRM, plus camera photos, voice notes, location,
PDF downloads, sharing, and WhatsApp / phone links that work properly on a phone.

## Getting the APK

Every push to `main` builds the app on GitHub. Open **Actions › Build Android app › the latest run** and download
`brg-crm-apk-…` at the bottom. Inside:

- `app-debug.apk`: the **test app** ("BRG CRM Test"). Install it on a phone (allow "install unknown apps").
- `app-release.aab`: the **Play Store** file. Only built once the signing key secrets below are added.

## First start

The app asks for the CRM address once:
- Testing on the office Wi-Fi: your PC's address + `/bathtub-crm`, for example `192.168.1.20/bathtub-crm`.
- Live: `https://crm.bathtubrepair.ae`.

Change it later: press and hold the app icon › **Change server address**.

## Play Store signing (later)

Create the upload key once, keep it safe (losing it means you cannot update the app), and add these repository
secrets in GitHub › Settings › Secrets and variables › Actions:
`BRG_KEYSTORE_BASE64` (the .jks file, base64), `BRG_KEYSTORE_PASSWORD`, `BRG_KEY_ALIAS`, `BRG_KEY_PASSWORD`.
