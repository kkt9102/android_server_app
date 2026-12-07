# Android 호환성 및 배포 기준

확인일: 2026-12-07. 정책은 변경될 수 있으므로 실제 제출 직전에 다시 확인한다.

## 앱 지원 설정

- 최소: Android 10 / API 29.
- 대상: Android 16 / API 36.
- CPU: ARM64 (`arm64-v8a`). x86·32비트 Android 미지원.
- 상위 OS 일괄 제한: 설정하지 않음. 검증되지 않은 버전과 설치 불가 버전을 혼동하지 않는다.

## 버전별 주요 제한

| Android | 제한 | 이 앱에 적용한 대응 |
|---|---|---|
| 10 이상, target 29 이상 | 앱 쓰기 가능 홈 디렉터리 실행 파일에 직접 exec 불가 | PRoot·QEMU 엔진과 라이브러리를 APK에 포함. PRoot 게스트 실행은 기기별 실측 필요 |
| 12 이상 | 백그라운드에서 foreground service 시작 제한 | 사용자가 화면에서 시작한 작업으로만 실행 |
| 13 이상 | 알림 런타임 권한 | 사용자에게 권한 요청. 거부 시에도 OS의 FGS 표시 정책 적용 |
| 14 이상 | target 23 미만 앱 신규 설치 차단. FGS 타입 선언 필요 | target 36 및 specialUse 타입·권한·용도 선언 |
| 15 이상 | target 24 미만 앱 신규 설치 차단. 16KB 페이지 크기 기기 등장 | target 36. JNI는 16KB 정렬. 모든 번들 ELF와 실제 16KB 런타임 검증 별도 필요 |
| 16 이상 | 최신 target 동작·장시간 실행 정책 적용 | target 36. 실기기·장시간 중단 복구 시험 필요 |

Android 14/15의 설치 제한은 **설치하는 앱의 targetSdk가 너무 오래된 경우**다. 현대 targetSdk의 앱 전체를 차단하는 상한 버전이 아니다.
따라서 이를 이유로 Android 14·15 사용자 전체를 스토어에서 제외하지 않는다.

## 실기기 APK 설치 확인

Galaxy Note10+ 5G(Android 12 / API 31)에서 APK 설치와 앱 실행을 확인했다. 최초 설치 시 추가 APK 검사 시간 초과가 관찰됐고, 휴대폰 재부팅 후 동일 APK를 USB로 설치해 성공했다.
이는 Android 12 전체가 설치 불가인 경우가 아니므로 OS 제외 설정을 추가하지 않는다. 검사 지연의 내부 원인은 미확정이며, 실기기의 Ubuntu 설치·서버 운영 검증과도 별개다.
[APK 설치 안내](../README.md#apk가-계속-설치-중일-때)와 [검증 기록](verification.md)을 참고한다.

## Play 배포에서 별도 판단할 항목

1. 공식 안내상 2026-08-31부터 일반 신규 앱·업데이트는 target API 36 이상 요구.
2. Play 외부에서 native 실행 코드 다운로드는 제한된다. 엔진은 APK에 넣지만 다운로드 Ubuntu 이미지의 PRoot 실행은 정책 검토가 필요하다. VM/인터프리터 예외가 모든 실행 방식의 승인을 보장하지는 않는다.
3. `specialUse` foreground service는 매니페스트 선언 외에 Play Console 용도 설명·심사 요건이 있다.
4. Android 15 이상을 대상으로 배포하는 64비트 네이티브 앱은 16KB 페이지 요구사항을 확인해야 한다.
5. 제조사 절전·사용자의 강제 중지·메모리 부족을 앱이 완전히 방지할 수 없다.

PRoot 방식의 문제가 확인된다면 OS 전체 차단 대신 해당 엔진 비활성화 또는 VM 전용 배포를 우선 검토한다.

## 공식 근거

- [Android 10 실행 파일 제한](https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission)
- [Android 14 전체 앱 변경](https://developer.android.com/about/versions/14/behavior-changes-all#minimum-target-api-level)
- [Android 15 최소 target 제한](https://developer.android.com/about/versions/15/behavior-changes-all#minimum-target-api-level)
- [Play target API 요구](https://developer.android.com/google/play/requirements/target-sdk)
- [Google Play Device and Network Abuse](https://support.google.com/googleplay/android-developer/answer/16559646)
- [Foreground service 타입: specialUse](https://developer.android.com/develop/background-work/services/fgs/service-types#special-use)
- [16KB 페이지 지원](https://developer.android.com/guide/practices/page-sizes)
