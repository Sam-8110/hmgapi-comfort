# Windows에서 고정 서명 키 준비하기

이 절차는 CI의 임시 키 대신 이후 업데이트에도 계속 사용할 개인 서명 키를 준비합니다.

## 먼저 알아둘 점

- 원 제작자 lemoyneiv의 서명 키는 제공되지 않았습니다. 이 절차는 사용자의 포크에서 사용할 새 작성자 키를 만듭니다.
- 새 작성자 UUID는 원 제작자의 UUID와 다릅니다. 이미 설치된 동일 모듈을 덮어쓰는 용도가 아닙니다.
- 기존 Comfort & Startup 모듈을 제거한 상태라는 전제에서 다음 설치 절차를 진행합니다. NEMESIS와 HMG-API 자체는 제거하지 않습니다.
- 개인 키 파일은 GitHub 저장소에 올리거나 채팅으로 보내면 안 됩니다.

## 1. Windows에 Java 설치 확인

JDK 17 이상을 설치하고 java와 keytool 명령을 사용할 수 있어야 합니다. Android Studio는 이 키 생성 단계에 필요하지 않습니다.

PowerShell을 열고 아래 명령으로 확인합니다.

```powershell
java -version
keytool -help
```

## 2. 키 생성 스크립트 실행

저장소의 tools/windows-create-signing-keys.ps1 파일을 Windows PC에 내려받습니다. PowerShell에서 해당 파일이 있는 폴더로 이동해 실행합니다.

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\windows-create-signing-keys.ps1
```

스크립트는 공식 HMG-API 1.1.0 SDK를 내려받고 SHA-256을 확인한 뒤, 사용자 프로필 아래 .hmgapi 폴더에 다음 파일을 만듭니다.

- author.key 및 author.key.pub: HMG-API 모듈 서명 키
- hmgapi-comfort-app.p12: Android APK 서명 키
- HMGAPI_AUTHOR_KEY_B64.txt, HMGAPI_APP_KEY_B64.txt: GitHub Secrets 등록용 비밀 문자열

스크립트를 다시 실행해도 기존 키를 덮어쓰지 않습니다.

## 3. GitHub Secrets 등록

GitHub 저장소 Sam-8110/hmgapi-comfort에서:

1. Settings → Secrets and variables → Actions로 이동합니다.
2. New repository secret을 누릅니다.
3. 이름을 HMGAPI_AUTHOR_KEY_B64로 입력하고, HMGAPI_AUTHOR_KEY_B64.txt의 전체 내용을 값에 붙여넣습니다.
4. 다시 New repository secret을 눌러 이름 HMGAPI_APP_KEY_B64를 만들고, HMGAPI_APP_KEY_B64.txt의 전체 내용을 붙여넣습니다.

두 비밀 문자열은 이 채팅, 저장소 코드, 이슈, PR 댓글에 붙여넣지 마세요.

## 4. 아직 차량에 설치하지 않기

Secrets 등록만으로 설치 가능한 패키지가 만들어지는 것은 아닙니다. 다음 단계에서 수동 실행 전용 서명 빌드 작업을 연결하고 생성된 패키지의 UUID·서명·체크섬을 확인해야 합니다. 그 검증 전에는 차량 설치를 진행하지 않습니다.