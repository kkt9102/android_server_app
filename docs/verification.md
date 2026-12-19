# 검증 기록

## 서버 프로세스 분리와 자동 복구 · 0.1.3

- Galaxy Note10+ 5G(Android 12)의 기존 설치와 다른 패키지로 테스트했다. `-PisolatedPhoneTest=true`를 지정하면 별도 테스트 앱으로 빌드된다. 배포본은 원래 패키지 ID를 사용한다.
- 빈 테스트 앱에서 Ubuntu 24.04 간편 설치 및 OpenSSH 인증과 명령 실행을 확인했다. 테스트 전용 포트가 비어 있는 기기에서만 `FullInstallTest`를 실행한다. 이후 같은 테스트 앱의 `RecoveryDeviceTest`를 `-e recovery cycle`로 실행해 WebView 터미널 연결, 엔진 종료, PID 변경, SSH 재응답 및 수동 중지를 확인했다.
- 테스트 앱에서 터미널을 연 뒤 Android의 프로세스 장애 명령으로 UI만 종료했다. 서버 PID가 바뀌지 않았고 USB 포워딩을 통한 SSH 배너 확인에 연속 성공했다. 서버 프로세스에 별도로 장애를 일으켰을 때는 새 PID로 서비스와 SSH가 복구됐다. 동일 테스트 APK를 데이터 유지 방식으로 다시 설치했을 때도 자동 시작과 수동 중지를 확인했다.
- 배포 APK와 v0.1.2의 공개 서명 인증서는 다르다. 기존 설치에는 덮어쓰지 않았고 앱 삭제나 데이터 이전도 하지 않았다. 기존 PRoot와 SSH 프로세스는 테스트 전후 동일했다.
- Android 16 에뮬레이터에서 RAM 설정 및 삭제 확인 GUI, 터미널 입력, PRoot·QEMU 실행과 PTY 검사를 통과했다. 별도의 Ubuntu 이미지가 필요한 에뮬레이터 테스트는 생략했다. JVM 단위 테스트 12개 통과, Android lint 오류 0개. 배포 APK 서명 검증과 네이티브 파일 14개 검사를 통과했다.
- 실제 WebView 업데이트와 기기 재부팅, 24시간 이상 운영, VM 부하·재부팅, 외부 인터넷 접속과 Google Play 배포는 검증하지 않았다.

## RAM 안내 GUI 검증 — 2026-12-09 / 0.1.2

- APK·테스트 APK 빌드와 Android lint 통과, 단위 테스트 9개 통과. 저용량 기기의 잘못된 최소 1GiB 강제 선택을 제거하고, 전체 RAM 상한과 현재 여유 기준 추천을 별도로 검증했다.
- Android 16 임시 에뮬레이터(RAM 4GB)에 v0.1.1 APK를 설치하고 가짜 디스크·서버 설정을 생성한 뒤 v0.1.2로 덮어설치했다. 두 APK의 공개 인증서가 일치하며, 업데이트 후 디스크 내용과 설정이 유지됐다.
- UI 통합 테스트 1개 통과: 전체·현재 여유·설정 최대 표시, 전용 RAM 화면에서 저장 확인 취소·저장, 디스크 보존, 기존 완전 삭제 확인·취소 흐름을 검증했다. GUI 화면을 직접 확인하고 테스트 수치를 명시한 실제 스크린샷을 README에 추가했다.
- 안내 화면은 실행 중에도 열리며, 실제 저장은 서버·터미널·설치 작업이 모두 중지됐을 때만 서비스에서 허용한다. 저장 전에는 새 선택값으로 시작하지 못하도록 버튼을 제어한다.
- 실기기의 실제 여유 RAM 변화, VM 종료·재부팅 후 게스트 RAM 측정 및 장시간 안정성은 미검증이다. 추천값과 설정 상한은 안전한 실행을 보장하지 않는다.
- v0.1.1과의 업데이트 보존 검증은 v0.1.0의 다른 서명 문제를 해결한 것이 아니다. v0.1.0 사용자는 백업 전 앱을 삭제하지 말아야 한다.

## 서버 관리 기능 검증 — 2026-12-09 / 0.1.1

- APK 빌드·Android lint 통과, 단위 테스트 8개 통과. 네이티브 Android 앱이므로 yarn lint 대신 Android lint를 사용했다.
- 삭제 안전성 테스트: Ubuntu·VM·초기화 데이터·서버 설정 제거, 무관한 파일 보존, 게스트 내부 및 루트 심볼릭 링크의 외부 대상 보존, 반복 삭제 확인.
- 실행·설치·터미널 동작 상태의 모든 조합에서 삭제·메모리 변경 차단 조건을 검증했다. 메모리 선택 범위는 1GB 단위, 최대 8GB이며 호스트용 2GB를 남기는 기준을 테스트했다.
- Android 16의 빈 읽기 전용 복제 에뮬레이터에서 UI 통합 테스트 1개 통과. 메모리 변경 취소·저장, 디스크 보존, 삭제 안내 표시·취소 시 보존·확인 시 삭제, 첫 설치 화면 복귀를 확인했다.
- 실제 서버·실기기 데이터는 삭제하지 않았다. 이번 변경으로 VM을 실제 재부팅한 뒤 게스트 RAM을 측정하는 실기기 시험은 수행하지 않았다.
- 0.1.0 배포 APK와 현재 개발용 서명은 다르며 기존 서명키를 찾지 못했다. 기존 앱 위의 데이터 유지 업데이트는 검증 실패(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`)이며, 이 빌드를 같은 서명의 업데이트로 안내하지 않는다. 백업 전 기존 앱을 삭제하면 안 된다.

검증일: 2026-12-07. Android 14·16 에뮬레이터 검증과 Galaxy Note10+ 5G(Android 12)의 APK 설치·앱 실행 검증을 구분한다.

## 빌드·정적 검증

- Android debug APK 빌드 성공.
- `:app:testDebugUnitTest`: 4개 성공. 체크섬 파싱, 압축 경로·링크 이탈 차단, NoCloud ISO 디렉터리·내용, 비밀번호 줄바꿈 삽입·포트 검증.
- `:app:lintDebug`: 오류 없이 통과. 최신 의존성 안내·한국어 리소스 분리·의도된 장시간 wake lock 등의 경고는 남아 있다.
- 최종 APK의 ARM64 실행 파일·라이브러리 14개(서버 전용 런타임 13개 + JNI 1개)의 ELF PT_LOAD 정렬이 모두 16KB 이상임을 확인.
- 최종 APK 메타데이터: `minSdk 29`, `targetSdk 36`, `arm64-v8a`, 버전 `0.1.0`, 약 18.3MB.
- 네이티브 Android 프로젝트이므로 `yarn lint`는 해당하지 않으며 Android lint로 검증했다.

## Android 12 / API 31 — Galaxy Note10+ 5G 실기기

- ARM64 실기기에서 Android의 APK 설치 화면이 10분 이상 진행되지 않는 현상을 조사했다. 이 단계에서는 앱의 Ubuntu 설치 코드가 실행되지 않는다.
- 재부팅 전 폰서버의 미완료 설치 세션 여러 개와 추가 APK 검사 시간 초과를 확인했다. 무결성 검사와 1차 검사는 통과했지만 완료 응답이 오지 않았다.
- 관련 로그 메시지는 `Integrity check passed`, `Unable to get APK Analysis scan result`, `Install-time verification timed out`이었다. 검증 지연이 전체 정체의 유일한 원인인지, 검사 내부에서 무엇이 지연됐는지는 확인하지 못했다.
- API 31 기준 APK 서명 검사와 ZIP 무결성 검사를 통과했다. GitHub에 게시된 APK의 SHA-256과 실기기에 전송한 로컬 APK가 일치했다.
- 사용자 승인 후 휴대폰을 재부팅하고 **동일 APK**를 `adb install --no-streaming -r`로 설치했다. 검사 완료와 `Success` 응답, 앱 콜드 시작의 `Status: ok` 및 전경 Activity를 확인했다.
- 앱 삭제·데이터 초기화·보안 설정 변경은 하지 않았다. 휴대폰에서 APK를 눌러 설치하는 경로의 재시험과 실기기 Ubuntu 설치·SSH·장시간 운영은 아직 검증하지 않았다.
- 설치 세션의 `sizeBytes=56,497,660`은 APK 파일 크기가 아니다. APK 19,193,396바이트 + 압축 해제될 ARM64 네이티브 파일 37,304,264바이트와 정확히 일치한다. 구버전 APK를 설치했다는 증거로 사용할 수 없다.
- 이 결과만으로 앱 코드 변경이나 Android 12 전체 차단을 정당화할 근거는 없다. 버전 0.1.0과 기존 APK를 유지하고 설치 안내를 보강했다.

APK SHA-256:

```text
1dae17dd48c25ec87dd4d25f7c7e74d32f56c89353fc31f024e7e48455415e26
```

공식 설명: [Google Play Protect의 외부 APK 검사](https://developers.google.com/android/play-protect/client-protections#real-time_protections_for_non-play_installs), [AOSP Android 12 설치 크기 산정 코드](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android12-release/services/core/java/com/android/server/pm/PackageManagerServiceUtils.java#883).
공식 설명은 검사·크기 계산의 일반 동작을 뒷받침하며, 해당 기기에서 발생한 시간 초과의 내부 원인까지 설명하지는 않는다.

## Android 14 / API 34

- APK 설치 성공, targetSdk 36 상태에서 실행.
- `RuntimeSmokeTest`: 4개 성공. APK 내 QEMU·qemu-img 실행, PRoot의 앱 데이터 ELF 실행, 실제 Ubuntu 24.04 ARM64 bash·glibc 실행, PTY 입출력·종료.
- `TerminalInputTest`: 한글 IME 조합의 단일 전송, Enter·물리 키·삭제 처리 성공.
- Ubuntu Base 24.04.5 다운로드·검증·설치, apt를 통한 OpenSSH 설치·구성 성공.
- 테스트에서 생성한 임시 비밀번호로 root SSH 인증 후 `id -u`, `uname -r` 명령 실행 성공. 초기 설치 검증 후 클라이언트 암호화 제공자 호환성을 수정해 설치된 서버에서 인증을 재검증했다.
- 앱 버튼의 foreground service 시작, 실제 SSH 배너 확인, 상태 UI·메모리 표시, 터미널 진입을 확인.
- Android 소프트웨어 키보드 중복 입력을 발견해 WebView의 IME 입력을 네이티브 InputConnection으로 교체했다. xterm.js는 화면 렌더링·ANSI/TUI 표시를 담당한다.

## Android 16 / API 36

- APK 설치 성공. 고버전 보안 정책 때문에 앱 설치가 차단되는 현상 없음.
- `RuntimeSmokeTest`: 실제 Ubuntu bash를 포함해 4개 성공.
- `TerminalInputTest`: 한글 조합·키 입력 테스트 성공.
- 공식 Ubuntu Cloud Image 24.04 ARM64를 SHA-256 검증한 뒤 설치·qcow2 크기 조정·NoCloud ISO 생성 성공.
- 서버용 최소 구성으로 소스 빌드한 QEMU TCG의 실제 Linux 부팅, root 비밀번호 SSH 인증, 명령 실행, 게스트 `poweroff` 정상 종료까지 통합 테스트 성공.
- 이 VM 통합 테스트는 약 107초 소요. **Mac에서 가속된 Android 에뮬레이터 안의 QEMU 테스트 전체 시간이며 노트10+의 성능 수치가 아니다.**
- 앱 UI의 foreground service 시작, SSH 응답 확인, QMP를 통한 안전한 중지 후 `서버 중지됨` 상태 전환도 확인했다.

## 미검증·제한

- 노트10+ 실기기의 Ubuntu 설치·엔진 실행·서버 운영. Android 10·11·13·15 및 기타 상위 버전의 실기기 호환성.
- 실제 16KB 페이지 기기에서의 런타임 동작. 현재 에뮬레이터는 4KB 페이지 환경이었다.
- 24~72시간 연속 운영, 메모리 부족·제조사 절전·네트워크 변경 후 복구.
- 외부 인터넷에서의 SSH 접속·Tailscale 연동·공유기 포트포워딩.
- Docker·PostgreSQL·Next/Nest 여러 서버 동시 운영. Docker는 VM 안에서 별도로 설치해야 한다.
- Play Console 심사·서명된 release 배포·라이선스 의무 이행 검토.

## 재실행

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
```

기본 기기 검증은 테스트 APK 설치 후 `RuntimeSmokeTest,TerminalInputTest`를 선택한다.
실제 Ubuntu rootfs 검증에는 테스트 기기의 앱 외부 파일 디렉터리에 공식 `ubuntu-base-test.tar.gz`를 별도로 제공해야 한다. 없으면 해당 항목은 skip된다.

대용량 통합 설치는 **서버가 없는 전용 테스트 기기**에서만 명시적으로 실행한다.

```sh
adb shell am instrument -w \
  -e class dev.phoneserver.app.FullInstallTest \
  -e fullInstall vm \
  dev.phoneserver.app.test/androidx.test.runner.AndroidJUnitRunner
```

`vm` 대신 `proot` 선택 가능. 테스트 비밀번호는 매번 생성하며 출력하지 않는다.
공식 이미지 fixture가 제공되면 공식 목록의 SHA-256으로 확인 후 재사용하고, 없으면 다운로드한다.
테스트는 생성한 게스트를 자동 삭제하지 않는다. 기존 서버가 있는 경우 기본적으로 실행을 거부한다.

## 공개 배포물 검사

- 네이티브 런타임은 11개 패키지·13개 ELF로 구성. Berkeley DB·JACK·SPICE·PulseAudio·GStreamer 제외.
- APK 내 로컬 개발자 경로·인증 토큰·개인키 마커 검사 통과.
- APK의 라이선스 자산과 원본 파일 일치, 네이티브 목록·16KB 정렬 검사 통과.
- 자체 코드 MIT와 외부 원래 라이선스를 분리하고, 원본 소스·Termux 빌드 스크립트·패치·고지를 대응 소스로 함께 제공.
