# manual-build — Google Maven 없이 APK 빌드

이 디렉터리는 **Google Maven(`dl.google.com` / `maven.google.com`)에 접근할 수 없는
환경**에서도 APK를 만들기 위한 대체 빌드입니다. 그런 환경에서는 Gradle이 AGP(Android
Gradle Plugin)·androidx·material 을 받지 못해 상위 폴더의 정상 Gradle 빌드가 실패합니다.

일반 PC(인터넷 정상)에서는 이 폴더를 쓸 필요가 없습니다. 최상위 `README.md`대로
안드로이드 스튜디오에서 여는 것이 정석입니다.

## 무엇이 다른가

동작은 원본과 **동일**하되, 외부 라이브러리 의존성을 제거한 플랫폼 전용 버전입니다.

| 원본 (`app/`)                     | 이 폴더 (`manual-build/`)                     |
|-----------------------------------|-----------------------------------------------|
| `AppCompatActivity` (androidx)    | `android.app.Activity` (플랫폼)               |
| `ContextCompat`/`ActivityCompat`  | `checkSelfPermission`/`requestPermissions` (API 23+, minSdk 28) |
| `Theme.Material3` (material)      | `@android:style/Theme.DeviceDefault.Light.NoActionBar` |

UI는 원본과 마찬가지로 코드로만 구성(`LinearLayout`/`TextView`/`Button`/`Spinner`/
`SeekBar`)하므로 화면·기능 차이가 없습니다. 블루투스 HID 마우스 로직은 그대로입니다.

## 빌드 방법

```bash
# 필요 도구 (Debian/Ubuntu)
apt-get install -y android-sdk-build-tools default-jdk zip unzip curl
# 빌드
bash manual-build/build-apk.sh
# 결과
#   manual-build/out/app-debug.apk
```

`build-apk.sh`는 접근 가능한 호스트에서만 툴체인을 조립합니다:

- `android.jar` (API 34) — github raw 미러
- `r8.jar` (d8 dexer) — `storage.googleapis.com/r8-releases`
- Kotlin 컴파일러·stdlib — Maven Central(`repo1.maven.org`)
- `aapt2` / `zipalign` / `apksigner` / `keytool` — 시스템(위 apt 패키지)

파이프라인: `aapt2 compile/link → kotlinc → d8 → zipalign → apksigner`.

## 설치

생성된 `app-debug.apk` 를 폰에 복사 후 설치합니다(설정에서 '출처를 알 수 없는 앱 설치'
허용 필요). 디버그 키로 서명되어 있습니다.
