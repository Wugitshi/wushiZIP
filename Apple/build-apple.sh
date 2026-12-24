#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ "$(uname -s)" != Darwin ]]; then
  echo 'Apple 原生打包需要 macOS 和 Xcode。' >&2
  exit 2
fi
xcodebuild -version
xcrun --find clang
dotnet --version
ROOT="$(cd .. && pwd)"
OUT="$ROOT/artifacts/apple/dist"
mkdir -p "$OUT"
APP='WushiZip.App/WushiZip.App.csproj'
dotnet restore "$APP" -p:NuGetAudit=false
for RID in maccatalyst-arm64 maccatalyst-x64; do
  dotnet publish "$APP" -c Release -f net11.0-maccatalyst -r "$RID" \
    -p:EnableCodeSigning=false -p:CreatePackage=false -p:NuGetAudit=false -p:AppleTargetFramework=net11.0-maccatalyst
  APP_BUNDLE="$(find "$ROOT/artifacts/apple/WushiZip.App/bin/Release/net11.0-maccatalyst/$RID" -maxdepth 2 -name '*.app' -type d -print -quit)"
  test -n "$APP_BUNDLE"
  test -f "$APP_BUNDLE/Contents/Info.plist"
  EXECUTABLE="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$APP_BUNDLE/Contents/Info.plist")"
  file "$APP_BUNDLE/Contents/MacOS/$EXECUTABLE" | grep 'Mach-O'
  codesign --force --deep --sign - "$APP_BUNDLE"
  codesign --verify --deep --strict "$APP_BUNDLE"
  ditto -c -k --sequesterRsrc --keepParent "$APP_BUNDLE" "$OUT/wushiZIP-$RID.zip"
  STAGE="$(mktemp -d)"
  ditto "$APP_BUNDLE" "$STAGE/wushiZIP.app"
  ln -s /Applications "$STAGE/Applications"
  hdiutil create -volname wushiZIP -srcfolder "$STAGE" -format UDZO -ov "$OUT/wushiZIP-$RID.dmg"
done
dotnet build "$APP" -c Release -f net11.0-ios -r iossimulator-arm64 -p:AppleTargetFramework=net11.0-ios -p:EnableCodeSigning=false -p:NuGetAudit=false
SIMULATOR="$(find "$ROOT/artifacts/apple/WushiZip.App/bin/Release/net11.0-ios/iossimulator-arm64" -maxdepth 2 -name '*.app' -type d -print -quit)"
test -n "$SIMULATOR"
ditto -c -k --sequesterRsrc --keepParent "$SIMULATOR" "$OUT/wushiZIP-ios-simulator-arm64.zip"
# Device-target code still needs the owner's Apple signing identity for installation.
dotnet publish "$APP" -c Release -f net11.0-ios -r ios-arm64 -p:AppleTargetFramework=net11.0-ios -p:EnableCodeSigning=false -p:BuildIpa=false -p:ArchiveOnBuild=false -p:NuGetAudit=false
DEVICE="$(find "$ROOT/artifacts/apple/WushiZip.App/bin/Release/net11.0-ios/ios-arm64" -maxdepth 2 -name '*.app' -type d -print -quit)"
test -n "$DEVICE"
IPA_STAGE="$(mktemp -d)"
mkdir -p "$IPA_STAGE/Payload"
ditto "$DEVICE" "$IPA_STAGE/Payload/wushiZIP.app"
(cd "$IPA_STAGE" && ditto -c -k --sequesterRsrc --keepParent Payload "$OUT/wushiZIP-ios-arm64-UNSIGNED.ipa")
cat > "$OUT/安装说明.txt" <<'EOF'
Mac：DMG 内拖动 wushiZIP.app 到 Applications。当前为本地 ad-hoc 签名，尚未 Apple 公证。
iOS Simulator：仅在 Apple Silicon Mac 的模拟器中安装，不适用于 iPhone。
ios-arm64-UNSIGNED.ipa：真机架构的未签名包，需要自己的 Apple 证书与设备描述文件重新签名后安装，不能直接当作已签名安装包。
EOF
(cd "$OUT" && shasum -a 256 ./*.zip ./*.dmg ./*.ipa > SHA256SUMS.txt)
echo "Apple bundles ready: $OUT"
