# 개발

## 시작하기

```bash
brew install xcodegen
xcodegen generate
open Simplify.xcodeproj
```

`Simplify.xcodeproj`는 `project.yml`에서 만들어지므로 커밋하지 않아요. 타깃이나 설정은 `project.yml`에서 바꾼 뒤 `xcodegen generate`를 다시 실행해요.

위젯과 App Group은 서명이 필요해요. Xcode › Settings › Accounts에 Apple ID가 있어야 하고, `project.yml`의 `DEVELOPMENT_TEAM`에는 개인 팀 ID가 들어 있어요. 다른 팀으로 빌드할 때만 바꿔요.

Google 캘린더를 쓰려면 `Config/Secrets.example.xcconfig`를 `Config/Secrets.xcconfig`로 복사하고 OAuth 클라이언트 ID를 넣어요. 이 파일은 git에 올라가지 않아요.

## 설치

```bash
scripts/install.sh
```

Release로 빌드해 `/Applications/Simplify.app`에 설치하고 다시 열어요. 빌드 결과는 `build/release.noindex`에 두고 앱 목록 등록을 해제해서, Launchpad·Spotlight·위젯 목록에 Simplify가 하나만 보여요.

개발 빌드도 같은 이유로 `.noindex`로 끝나는 폴더에 만들어요(예: `-derivedDataPath build/dev.noindex`). 그 밖의 폴더에 만든 앱을 실행하면 macOS가 앱으로 등록해서 목록에 하나 더 생겨요.

Debug 빌드에는 위젯을 넣지 않아요. 위젯이 들어 있는 개발 빌드를 실행하면 같은 번들 ID라서 설치된 앱의 위젯을 가로채고, 바탕화면에 놓아 둔 위젯이 사라져요. 위젯 자체를 시험할 때만 `SIMPLIFY_DEBUG_WIDGETS=YES`를 붙여 빌드하고, 끝나면 `scripts/install.sh`로 다시 설치해요.

## 구조

| 경로 | 내용 |
| --- | --- |
| `Apps/macOS` | 메인 앱 (SwiftUI, macOS 26+) |
| `Apps/iOS` | iPhone·iPad 앱 (iOS 26+). 좁은 화면(휴대폰 화면)과 너비 전환(`ScreenRoot`) |
| `Apps/Shared` | 두 앱이 같이 쓰는 코드: Mac 창 화면 전체(달력, 패널, 일정 팝오버·편집기, 할 일 목록, 메모 탭, 설정 상자, 메뉴 명령)와 캘린더, 할 일, 메모 서식, 수식 그림 등. iPad의 넓은 화면이 그대로 써요 |
| `Widgets` | Mac WidgetKit 확장 |
| `WidgetsiOS` | iPhone 위젯 (홈 화면, 잠금 화면) |
| `Packages/SimplifyKit` | 앱·위젯이 함께 쓰는 코드 |
| `Apps/android` | Android 앱 (Kotlin, 갤럭시 폴드8 기준). `core`는 SimplifyKit을 옮긴 JVM 모듈, `app`은 Compose 화면과 Glance 위젯 |
| `design` | 디자인 토큰(`tokens.json`)과 앱 아이콘 원본 |

제품 방향과 원칙은 [PRODUCT.md](PRODUCT.md), 디자인 기준은 [DESIGN.md](DESIGN.md), 기기 사이 동기화 파일 형식은 [docs/SYNC_FORMAT.md](docs/SYNC_FORMAT.md), 휴대폰 화면·밀기 규칙·위젯·링크와 iOS ↔ Android 대응은 [docs/MOBILE_SCREENS.md](docs/MOBILE_SCREENS.md)에 있어요.

## iPhone·iPad 앱

```bash
xcodegen generate
xcodebuild -project Simplify.xcodeproj -scheme SimplifyiOS -destination 'platform=iOS Simulator,name=iPhone 17' \
  -derivedDataPath build/ios.noindex build
```

iPhone 앱은 번들 ID `dev.yoom.simplify.ios`, App Group `group.dev.yoom.simplify`를 써요(iOS의 App Group은 `group.`으로 시작해야 해요). Google 로그인은 iOS용 OAuth 클라이언트 ID를 `Config/Secrets.xcconfig`의 `GOOGLE_IOS_CLIENT_ID`에 넣어야 켜져요. 없으면 설정에서 Google 추가가 꺼져 있어요.

iPad는 창 너비가 `MainView.minWidth`(790pt) 이상이면 Mac 화면(`Apps/Shared`의 `MainView`), 좁으면 휴대폰 화면(`RootView`)이에요(docs/MOBILE_SCREENS.md §8). 같은 코드를 두 플랫폼이 컴파일하므로 AppKit 부분은 `#if os(macOS)`로 나누고, 플랫폼마다 다른 것은 `Apps/Shared/Platform.swift`의 이름으로 받아요: `PanelMemos`(Mac `MemoBook`, iOS `PhoneMemos` — iOS에서 메모를 쓰는 곳은 하나뿐), `PanelDraft`(메모 탭이 묻는 열린 메모: Mac `MemoDraft`, iOS `PhoneMemos`), `PlatformFont`. 모습은 Mac이 기준이라 공유 화면을 고치면 Mac 스냅숏으로 바뀐 데가 없는지 확인해요.

시뮬레이터 예시 데이터: `SIMCTL_CHILD_SIMPLIFY_SAMPLE=1 xcrun simctl launch <udid> dev.yoom.simplify.ios`(메모리에만, 시뮬레이터 자료는 건드리지 않음). `SIMCTL_CHILD_SIMPLIFY_SHOT`으로 화면을 골라요(`PhoneSample.swift`; iPad 넓은 화면은 `wide`, `wide-event`, `wide-editor`, `wide-scope`, `wide-write`, `wide-all`, `wide-settings`, `wide-general`).

### Mac 스냅숏을 실제 자료 없이

`SIMPLIFY_SNAPSHOT=sample`은 예시 일정·메모로 창을 PNG로 그려요. 서명한 Debug 앱은 설치된 앱과 같은 샌드박스 컨테이너를 써서 그 PNG를 터미널에서 읽기 어렵고 실제 저장소를 열기도 해요. 서명하지 않은 빌드를 따로 만들어 `open`으로 띄우면 App Group이 없어 저장소가 `CFFIXED_USER_HOME` 아래에 새로 생기고, PNG는 `$(getconf DARWIN_USER_TEMP_DIR)`에 떨어져요:

```bash
xcodebuild -scheme Simplify -destination 'platform=macOS' -derivedDataPath build/macsnap.noindex CODE_SIGNING_ALLOWED=NO build
open -n -W --env SIMPLIFY_SNAPSHOT=sample --env CFFIXED_USER_HOME=/tmp/simplify-snap \
  build/macsnap.noindex/Build/Products/Debug/Simplify.app
ls "$(getconf DARWIN_USER_TEMP_DIR)"snapshot-*.png
```

바이너리를 직접 실행하면 창이 뜨지 않아 멈출 수 있어서 `open`으로 띄워요. 같은 분 안에 고치기 전·후 빌드를 차례로 돌리면 현재 시각 점 말고는 픽셀이 같아야 해요. 이 실행은 `~/Library/Preferences/dev.yoom.simplify.plist`, `dev.yoom.simplify.snapshot.plist`(샌드박스 밖, 설치된 앱은 읽지 않음)를 만들어요. 끝나면 지워요.

## Android 앱

Android Studio(JDK는 Studio에 든 것을 써요)와 SDK가 있어야 해요. 첫 실행 마법사로 SDK를 받으면 `Apps/android/local.properties`가 생겨요(git에 올라가지 않아요).

```bash
cd Apps/android
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :core:test :app:assembleDebug
```

- 휴대폰에 설치: USB 디버깅을 켜고 연결한 뒤 `scripts/install-android.sh`. Release로 빌드해 데이터를 지우지 않고 덮어 설치하고 앱을 열어요. 기기가 여럿이면 `scripts/install-android.sh <serial>`.
- 서명: Debug·Release 모두 이 프로젝트의 키 하나(`~/.android/simplify.keystore`, 처음 쓰던 컴퓨터의 디버그 키를 옮긴 것)로 서명해요. 저장소에는 없으니 다른 컴퓨터에서 빌드하려면 그 파일을 같은 자리에 복사해요(다른 자리면 `~/.gradle/gradle.properties`에 `simplify.keystore=<경로>`). 키가 같아야 폰의 앱이 지워지지 않고 업데이트되고, Google 로그인(Drive·캘린더)도 돼요: Google Cloud 프로젝트의 Android OAuth 클라이언트가 패키지 `dev.yoom.simplify` + 이 키의 SHA-1로 확인해서 코드에 클라이언트 ID가 없어요(`keytool -list -v -keystore ~/.android/simplify.keystore -storepass android`). 키 파일이 없으면 설치 스크립트가 멈추고, Debug는 그 컴퓨터의 디버그 키로 서명돼 폰의 앱을 덮어 설치하지 못해요.
- 화면: 안쪽 화면 폭이 790dp 이상(폴드 펼쳐서 가로)이면 Mac 화면(`wide/`), 좁으면 휴대폰 화면(`phone/`)이에요. 기준은 [docs/MOBILE_SCREENS.md](docs/MOBILE_SCREENS.md) §7·§8.
- 에뮬레이터: Samsung 공식 Galaxy Z Fold8 스킨으로 만든 AVD 둘, `Galaxy_Z_Fold8_Main`(펼친 화면, 가로 932×704dp)과 `Galaxy_Z_Fold8_Cover`(475×751dp).
- 예시 데이터(Debug만): `adb shell am start -n dev.yoom.simplify/.MainActivity --es SIMPLIFY_SAMPLE 1 --es SIMPLIFY_SHOT month`. 메모리에만 두고 네트워크를 막아서 실제 계정에 쓰지 않아요(`PhoneSample.kt`의 화면 이름: month, week, memo, todo, settings, wide, wide-event, wide-settings 등). 실제로 쓰기 전에 `adb shell am force-stop dev.yoom.simplify`로 꼭 끄고 다시 열어요.
- 링크 시험: `adb shell am start -a android.intent.action.VIEW -d 'simplify://memo/2026-12-07?scope=week'`.
- 디자인 토큰: `scripts/gen-tokens.py`가 Swift와 함께 `app/.../ui/Tokens.kt`도 만들어요.

## 테스트

```bash
swift test --package-path Packages/SimplifyKit
(cd Apps/android && ./gradlew :core:test)   # Android core: Swift 테스트를 옮긴 것, 같은 Fixtures를 읽어요
```
