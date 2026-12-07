# 검증 기록

검증일: 2026-12-07. 실제 갤럭시 노트10+는 연결되지 않았다.

## 빌드·정적 검증

- Android debug APK 빌드 성공.
- `:app:testDebugUnitTest`: 4개 성공. 체크섬 파싱, 압축 경로·링크 이탈 차단, NoCloud ISO 디렉터리·내용, 비밀번호 줄바꿈 삽입·포트 검증.
- `:app:lintDebug`: 오류 없이 통과. 최신 의존성 안내·한국어 리소스 분리·의도된 장시간 wake lock 등의 경고는 남아 있다.
- 최종 APK의 ARM64 실행 파일·라이브러리 14개(서버 전용 런타임 13개 + JNI 1개)의 ELF PT_LOAD 정렬이 모두 16KB 이상임을 확인.
- 최종 APK 메타데이터: `minSdk 29`, `targetSdk 36`, `arm64-v8a`, 버전 `0.1.0`, 약 18.3MB.
- 네이티브 Android 프로젝트이므로 `yarn lint`는 해당하지 않으며 Android lint로 검증했다.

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

- 노트10+ 실기기, Android 10·11·12·13·15 및 기타 상위 버전의 실기기 호환성.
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
