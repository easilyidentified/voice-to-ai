# voice-to-ai

버튼을 누르고 말하면 AI에게 일을 맡기는 앱의 실험용 저장소.

- 설치와 시험: [TESTING.md](TESTING.md)
- 빌드: JDK 17과 Android SDK(platform 36, build-tools 36.0.0)를 `JAVA_HOME`, `ANDROID_HOME`에 지정하고
  `./gradlew testDebugUnitTest lintDebug assembleDebug`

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
