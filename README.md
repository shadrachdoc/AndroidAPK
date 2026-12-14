# CorpV3 Receipts (Android)

Snap a receipt → it's auto-cropped (like Adobe Scan), the date / shop / amount are read on the phone,
and it's saved as `2026-01-15_Tesco-Express_10.65.pdf` into a shared Google Drive.

| Button | Use for | Drive folder | Report |
|---|---|---|---|
| **Scan** | Company card | `CorpV3 Receipts/Scan/YYYY-MM` | Monthly |
| **Claim** | Personal card, to claim back | `CorpV3 Receipts/Claim/YYYY-MM` | Monthly |
| **Home** | Home expenses | `CorpV3 Receipts/Home/YYYY-MM` | Monthly |
| **Self Assessment** | Tax return documents | `CorpV3 Receipts/SelfAssessment/YYYY-MM` | UK tax year (6 Apr – 5 Apr) |

Reports merge every receipt for the period (from both phones) into one PDF with a summary page
(date, shop, amount, total) at the end, then Share / Save to Drive (`CorpV3 Receipts/Reports`) / Save to phone.

## Google Drive backend
`google-apps-script/Code.gs` – paste into script.google.com on the company account, set `KEY`,
Deploy → Web app (Execute as: Me, Access: Anyone). Put the `/exec` URL + key in the app's ⚙️ settings.

## Build
```
./gradlew testDebugUnitTest assembleRelease   # APK: app/build/outputs/apk/release/app-release.apk
```
GitHub Actions (`.github/workflows/build-apk.yml`) builds the APK on every push – download it from the run's Artifacts.
Android 8.0+ (minSdk 26). The repo includes the signing keystore so updates install over older versions – keep the repo private.
