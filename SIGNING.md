# Signing

The app is signed with a fixed key committed at `app/signbridge.keystore`
(password `signbridge`, alias `signbridge`, valid 100 years). Local builds and GitHub Actions builds
therefore produce APKs with the **same signature**, and every new APK installs over the old one,
keeping your trained gestures and settings. No secrets to configure.

First install only: uninstall any older copy that was signed with a different key.
Keep this keystore file; replacing it forces an uninstall/reinstall.
