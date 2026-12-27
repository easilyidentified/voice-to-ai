# 말로 AI (voice-to-ai)

버튼을 누르고 말하면, 고른 AI 앱이 입력창에 글이 채워진 채로 열리는 Android 앱입니다.

[![Android 앱 다운로드](docs/download.svg)](https://github.com/easilyidentified/voice-to-ai/releases/latest/download/voice-to-ai.apk)

누르면 설치 파일(APK)을 바로 받습니다. 받은 뒤에는 [설치](#설치) 순서를 따라 하세요.

- 화면 끝의 가는 선을 누른 채 한국어로 말하고, 원하는 AI 앱 쪽으로 조금 움직여 손을 떼면 그 앱이 열립니다.
- 선을 짧게 누르면 손을 떼고 말할 수 있고, 보내기 전에 글을 고칠 수 있습니다.
- 원할 때만 클립보드의 글이나 이미지를 함께 보냅니다.
- 전송은 AI 앱에서 직접 누릅니다. 이 앱은 대신 누르지 않습니다.

AI 앱은 휴대폰에 따로 설치되어 있어야 합니다. 글 공유를 받는 앱이면 최대 7개까지 고를 수 있습니다.

## 필요한 것

- Android 10 이상
- 휴대폰에서 작동하는 음성 인식기(Google 음성 서비스 등)

시험한 기기는 **Galaxy A55(Android 16) 한 대뿐**입니다. 다른 기기와 Android 버전에서는 잘 되지 않을 수 있습니다.

## 설치

1. 휴대폰에서 [최신 설치 파일](https://github.com/easilyidentified/voice-to-ai/releases/latest/download/voice-to-ai.apk)을 받습니다. 이전 버전은 [Releases](../../releases)에 있습니다.
2. 받은 파일을 누릅니다. "출처를 알 수 없는 앱" 안내가 나오면 **설정**에서 지금 쓰는 브라우저나 파일 앱의 **이 출처 허용**을 켭니다.
3. **설치**를 누릅니다. Google Play에 올린 앱이 아니어서 Play 프로텍트 경고가 나올 수 있습니다. 이 저장소에서 받은 파일이 맞을 때만 **세부정보 더보기 → 무시하고 설치**를 누르세요.
    - 삼성 휴대폰에서 설치가 막히면 설정 → 보안 및 개인정보 보호 → **보안 위험 자동 차단**을 잠시 끄고, 설치한 뒤 다시 켜세요.
4. 설치가 끝나면 2번에서 켠 **이 출처 허용**을 다시 꺼도 됩니다.
5. **말로 AI**를 열고 화면 순서대로 권한을 허용한 다음 **가장자리 버튼 켜기**를 켭니다.

권한 화면에서 막히거나 자세한 사용법이 필요하면 [TESTING.md](TESTING.md)를 보세요.

### 업데이트

자동 업데이트도, 새 버전 알림도 없습니다. Releases에서 새 APK를 직접 받아 그대로 설치하세요. 기록과 설정은 유지됩니다.

**디버그 서명 버전(0.4 이하 `app-debug.apk`나 직접 빌드한 디버그 APK)에서 옮길 때는 먼저 삭제해야 합니다.** 서명이 달라 그 위에 설치되지 않습니다. 삭제하면 말한 기록과 설정이 모두 지워지므로, 필요한 글은 **기록 보기 → 복사**로 먼저 옮겨 두세요.

## 권한과 이유

| 권한 | 이유 |
|---|---|
| 마이크 | 말을 글로 바꾸기. 말하기 창이 열려 있을 때만 씁니다 |
| 다른 앱 위에 표시 | 화면 끝에 버튼 띄우기 |
| 포그라운드 서비스 | 다른 앱을 쓰는 동안 버튼 유지. 이 서비스는 마이크를 쓰지 않습니다 |
| 알림 (선택) | 버튼이 켜져 있다는 알림. 허용하지 않아도 버튼은 뜹니다 |

## 개인정보

- **말한 내용은 선택한 음성 인식기의 제공 업체(Google, 삼성 등)로 전송될 수 있습니다.** 음성 인식은 이 앱이 아니라 휴대폰의 인식기가 합니다.
- 이 앱에는 인터넷 권한이 없습니다. 앱이 직접 서버로 보내는 것은 없습니다.
- 글과 직접 켠 클립보드 내용은 고른 AI 앱에 전달됩니다. 그다음 처리는 그 앱의 정책을 따릅니다.
- 최근에 말한 글 20개는 휴대폰 안에만 저장되고 앱에서 지울 수 있습니다. 취소한 말도 남습니다. 클립보드 내용은 기록에 저장하지 않습니다.

## 권리

- 이 저장소의 소스 코드에는 라이선스를 부여하지 않습니다. **모든 권리를 보유합니다(All rights reserved).**
- 다만 Releases에 올린 APK는 누구나 개인적인 용도로 설치하고 사용할 수 있습니다.
- AndroidX, Kotlin 표준 라이브러리, Gradle Wrapper 같은 제3자 구성 요소에는 각자의 라이선스([Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0))가 적용됩니다.
- AI 앱의 이름과 아이콘은 각 소유자의 것입니다. 이 앱은 해당 회사들과 제휴하거나 보증, 후원을 받은 관계가 아닙니다.

## 빌드

JDK 17과 Android SDK(platform 36, build-tools 36.0.0)를 `JAVA_HOME`, `ANDROID_HOME`에 지정하고 실행합니다.

```
./gradlew testDebugUnitTest lintDebug assembleDebug
```

서명 키는 저장소에 없습니다. 키 없이 `assembleRelease`를 실행하면 서명되지 않은 APK가 나옵니다.
서명하려면 `GRADLE_USER_HOME`의 `gradle.properties`에 `voiceToAi.signing=<properties 파일 경로>`를 적습니다.
그 파일에는 `storeFile`, `storePassword`, `keyAlias`가 필요합니다.

## 구조

| 파일 | 역할 |
|---|---|
| `ButtonService` | 화면 끝의 선. 손가락 위치를 창에 전달. 마이크는 쓰지 않음 |
| `PressGesture` | 한 번의 터치가 탭, 보내기, 취소 중 무엇인지 결정 |
| `PanelActivity` | 투명한 창. 마이크, 클립보드, 공유를 연결 |
| `PanelView`, `Fan` | 그리기와 움직임, 아이콘 배치와 방향 선택. 시안은 [docs/design/mockup.html](docs/design/mockup.html), 거리는 `Fan.DISTANCE` |
| `Dictation`, `Transcript` | 음성 인식, 쉬는 구간 잇기 |
| `Recognizer` | 인식기 하나를 만들고 닫기, 어떤 인식기를 쓸지 고르기 |
| `SpeechLog` | 최근 10번 사용의 인식기 콜백 순서와 길이 기록. 말한 내용은 없음 |
| `ClipboardBox` | 클립보드 종류 확인, 켤 때만 읽기, 이미지 임시 복사 |

마이크를 투명한 창에서 쓰는 이유: Android는 다른 앱이 앞에 있을 때 마이크 포그라운드 서비스를 새로 만들지 못하게 하며,
[예외 목록](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)에 떠 있는 버튼(오버레이)이 없습니다.
화면에 보이는 창은 이 제한을 받지 않습니다.
