# Contributing

Fork the repo, create a branch, and open a PR explaining the change and how
you tested it. Use synthetic barcode frames and fictional workbook data.
Never commit generated binaries, secrets, signing keys, customer data or
pairing QR codes.

## Build and test

Linux build host with JDK 21, Go 1.26.4, curl, unzip, zip, and keytool:

```sh
./android/bootstrap-sdk.sh
./android/test.sh
(cd receiver && go test ./...)
(cd receiver && GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -o BarcodeBridge.exe .)
```

To build a signed APK, create your own Android signing key with keytool, put
its password in a permission-restricted file outside the repo, then run:

```sh
SIGNING_KEY=/path/to/keystore SIGNING_PASS_FILE=/path/to/password-file ./android/build.sh
```

A fork's APK will not update an install signed by a different key. Test on an
Android device and a Windows PC with desktop Excel before claiming hardware
compatibility. Start with a workbook copy and verify empty writes, overwrite
cancellation, stale previews, and batch assignment across two worksheets.
