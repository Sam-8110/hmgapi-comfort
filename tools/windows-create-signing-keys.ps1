# Creates persistent HMG-API author and Android APK signing keys on Windows.
# Private keys stay under %USERPROFILE%\.hmgapi and are never uploaded by this script.
$ErrorActionPreference = "Stop"
$Root = Join-Path $env:USERPROFILE ".hmgapi"
$SdkDir = Join-Path $Root "sdk-1.1.0"
$SdkZip = Join-Path $Root "hmgapi-mod-sdk-1.1.0.zip"
$SdkUrl = "https://github.com/Open-HMG/HMG-API/releases/download/v1.1.0/hmgapi-mod-sdk-1.1.0.zip"
$ExpectedSha = "2e4eba9f370b5536d1e38bdf12cba5436fdb2c784505842e1ccd6660e9d5ef8f"
$AuthorKey = Join-Path $Root "author.key"
$AppKey = Join-Path $Root "hmgapi-comfort-app.p12"
New-Item -ItemType Directory -Force -Path $Root | Out-Null
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { throw "Java가 설치되어 있지 않습니다. JDK 17 이상을 설치한 뒤 다시 실행하세요." }
if (-not (Get-Command keytool -ErrorAction SilentlyContinue)) { throw "keytool을 찾을 수 없습니다. JDK가 PATH에 등록되어 있는지 확인하세요." }
if (-not (Test-Path (Join-Path $SdkDir "lib\hmgapi-engine.jar"))) {
    Write-Host "공식 HMG-API 1.1.0 SDK 다운로드 중..."
    Invoke-WebRequest -Uri $SdkUrl -OutFile $SdkZip
    $ActualSha = (Get-FileHash -Algorithm SHA256 $SdkZip).Hash.ToLowerInvariant()
    if ($ActualSha -ne $ExpectedSha) { Remove-Item $SdkZip -Force; throw "SDK SHA-256 검증 실패. 파일을 삭제했습니다." }
    if (Test-Path $SdkDir) { Remove-Item $SdkDir -Recurse -Force }
    Expand-Archive -Path $SdkZip -DestinationPath $SdkDir -Force
}
$EngineJar = Join-Path $SdkDir "lib\hmgapi-engine.jar"
if (-not (Test-Path $AuthorKey)) {
    Write-Host "새 HMG-API 작성자 서명 키 생성 중..."
    & java -cp $EngineJar hmgapi.engine.Signing keygen $AuthorKey
    if ($LASTEXITCODE -ne 0) { throw "작성자 서명 키 생성에 실패했습니다." }
} else { Write-Host "기존 작성자 키를 유지합니다." }
if (-not (Test-Path $AppKey)) {
    Write-Host "Android 앱 서명 키 생성 중..."
    & keytool -genkeypair -keystore $AppKey -storetype pkcs12 -storepass example -keypass example -alias app -keyalg RSA -keysize 2048 -validity 15000 -dname "CN=Comfort and Startup Gen5W"
    if ($LASTEXITCODE -ne 0) { throw "APK 서명 키 생성에 실패했습니다." }
} else { Write-Host "기존 APK 서명 키를 유지합니다." }
$Uuid = (& java -cp $EngineJar hmgapi.engine.Signing uuid "$AuthorKey.pub" | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or -not $Uuid) { throw "작성자 키 UUID 확인에 실패했습니다." }
[Convert]::ToBase64String([IO.File]::ReadAllBytes($AuthorKey)) | Set-Content -NoNewline -Encoding ascii (Join-Path $Root "HMGAPI_AUTHOR_KEY_B64.txt")
[Convert]::ToBase64String([IO.File]::ReadAllBytes($AppKey)) | Set-Content -NoNewline -Encoding ascii (Join-Path $Root "HMGAPI_APP_KEY_B64.txt")
Write-Host ""
Write-Host "키 생성 및 확인 완료"
Write-Host "작성자 UUID: $Uuid"
Write-Host "개인 키 위치: $Root"
Write-Host "GitHub Secrets: HMGAPI_AUTHOR_KEY_B64.txt -> HMGAPI_AUTHOR_KEY_B64"
Write-Host "GitHub Secrets: HMGAPI_APP_KEY_B64.txt -> HMGAPI_APP_KEY_B64"
Write-Warning "TXT 파일은 개인 키 비밀정보입니다. GitHub Secrets 외에는 공유하거나 저장소에 올리지 마세요."
Write-Warning "키 파일과 암호를 잃어버리면 이후 업데이트가 불가능할 수 있습니다. 안전한 오프라인 백업을 보관하세요."
