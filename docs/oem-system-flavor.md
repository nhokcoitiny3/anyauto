# OEM system flavor

`ANYAUTO_FLAVOR=oem` creates only `anyauto-oem.apk`, package
`com.mag.anyauto2.oem`, labelled **AnyAuto OEM**. It is intentionally not an
AAB/Play artifact and will not use `keys/anyauto.keystore`.

The build requires all of these environment variables supplied by protected OEM
build infrastructure: `ANYAUTO_OEM_KEYSTORE`, `ANYAUTO_OEM_KEY_ALIAS`,
`ANYAUTO_OEM_STORE_PASS`, and `ANYAUTO_OEM_KEY_PASS`. Password values are
passed to apksigner by environment reference and must not be committed or put in
build logs.

The OEM must install the APK as a `priv-app` and copy
`oem/privapp-permissions-anyauto.xml.template` to the matching partition's
`etc/permissions/` directory. The template is not a permission bypass and has
no effect for a Play, test, sideloaded, or differently signed package. Use an
OEM image/OTA update path with a compatible signing lineage; GitHub updater and
UnknownAuto update flow are disabled for this package.

The included `oem/Android.bp.template` is metadata for an OEM tree, not a
drop-in guarantee. The OEM must select the real certificate, partition, SELinux
policy, Android Auto integration, allowlist enforcement, and device-level tests.
Confirm `WRITE_SECURE_SETTINGS` with `checkSelfPermission` and exercise the
actual settings writes on every supported build.
