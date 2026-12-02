# Signing (local / CI)

This app supports a stable release signing key so updates can be installed over previous versions. **Do not commit keystore or passwords.**

## Local
1. Generate a keystore once and keep it backed up securely:
   `keytool -genkeypair -v -keystore release.keystore -alias gesture -keyalg RSA -keysize 2048 -validity 10000`
2. Copy `keystore.properties.example` to `keystore.properties` and fill in real passwords/path.
3. Build release in CI/local Android SDK environment: `./gradlew assembleRelease`.

`keystore.properties`, `*.jks`, `*.keystore`, and release artifacts are gitignored.

## GitHub Actions
Store secrets, do not put them in repo:
- `ANDROID_KEYSTORE_BASE64` - base64 of `release.keystore`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS` (e.g. `gesture`)
- `ANDROID_KEY_PASSWORD`

Workflow steps (example):
```yaml
- name: Decode keystore
  run: echo "$ANDROID_KEYSTORE_BASE64" | base64 -d > release.keystore
  env:
    ANDROID_KEYSTORE_BASE64: ${{ secrets.ANDROID_KEYSTORE_BASE64 }}
- name: Create keystore.properties
  run: |
    cat > keystore.properties <<EOF
    storeFile=release.keystore
    storePassword=${{ secrets.ANDROID_KEYSTORE_PASSWORD }}
    keyAlias=${{ secrets.ANDROID_KEY_ALIAS }}
    keyPassword=${{ secrets.ANDROID_KEY_PASSWORD }}
    EOF
- name: Build release
  run: ./gradlew assembleRelease
```

Use the **same keystore** for all future updates; changing it requires uninstall/reinstall for users.
