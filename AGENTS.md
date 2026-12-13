# LuvBox 안드로이드 작업 규칙 (AGENTS)

이 저장소에서 코드·화면·문서·릴리스를 다룰 때 지키는 기준입니다. 빌드 방법은 [DEVELOPMENT.md](DEVELOPMENT.md)에 있습니다.

## 1. 사용자가 읽는 글

- 대상: 앱 화면과 안내 문구(`android/app/src/main`의 한글 문자열), `README.md`, GitHub 릴리스 본문.
- 짧고 쉬운 한국어로 씁니다. 앱을 만드는 데 쓴 도구·라이브러리 이름, 내부 파일 이름, 오류 종류 이름, 체크섬 같은 개발 용어를 넣지 않습니다.
- 작은따옴표로 적는 버튼 이름(‘…’)은 실제 화면의 글자와 같아야 합니다.
- `tools/check_wording.py`와 `tests/test_wording.py`, `tests/test_android_release.py`가 검사합니다. 릴리스 스크립트도 먼저 검사합니다.
- 릴리스 본문은 한 줄 소개, `### 주요 변경 사항` 3~4줄, `### 받는 법`만 씁니다. `### 주요 변경 사항` 아래의 `- ` 줄이 앱의 새 버전 안내에 그대로 보입니다.

## 2. 저장 엔진은 사본

- `luvbox/`는 PC판(white-critter/LuvBox)의 엔진을 그대로 가져온 사본입니다. 여기서 고치지 않습니다.
- 엔진을 바꿔야 하면 PC판에서 바꾸고 PC판 테스트를 통과시킨 뒤 `tools/sync_engine.py`로 가져옵니다.
- 폰에서만 필요한 동작은 `android/app/src/main/python/luvbox_android`에 둡니다.

## 3. 데이터와 기기

- 테스트 파일은 `luvbox`를 불러오기 전에 `from tests import app_data_isolation`을 먼저 불러옵니다.
- PC의 실제 LuvBox 데이터, 사용자의 미디어 폴더, 예약 작업을 건드리지 않습니다.
- 기기 확인은 전용 에뮬레이터에서만 합니다. 다른 작업이 쓰는 에뮬레이터나 사용자의 폰을 조작하지 않습니다.
- X 로그인은 사용자가 직접 합니다. 로그인 정보는 화면·기록·파일 어디에도 그대로 남기지 않습니다.
- `docs/plans/`, `.superpowers/`, `.test-output/`, `android/release/`, 빌드 산출물은 커밋하지 않습니다.

## 4. 서명 키

- 릴리스는 이 PC의 Windows 키 보관소에 있는 키 하나로만 서명합니다(`android/release_key.ps1`, 표식은 `android/release-key.sha256`).
- 키를 내보내거나 복사·출력·삭제·교체하지 않습니다. 릴리스 빌드 말고는 아무것도 서명하지 않습니다.
- 다른 키로 서명한 앱은 설치된 앱이 업데이트로 받아들이지 않습니다. 키가 없는 PC에서는 릴리스를 만들 수 없다고 알립니다.
- 테스트는 `LuvBoxAndroidSigningTest-`로 시작하는 임시 이름만 씁니다.

## 5. 릴리스 절차

- 버전은 `android/version.txt` 하나가 기준입니다.
- 순서: 전체 `unittest` → `android\build.ps1 -Serial <에뮬레이터>` 기기 점검 → `android\release.ps1` → 커밋 → 태그 `v<버전>` → GitHub 릴리스에 `LuvBox.apk` 올리기.
- 저장소 이름, 파일 이름 `LuvBox.apk`, 태그 모양 `v1.2.3`은 설치된 앱과의 약속입니다. 바꾸지 않습니다.
- 올린 뒤 `LuvBox.apk`를 다시 내려받아 `android/release/`의 파일과 같은지, 서명이 맞는지 확인합니다.
- 원격 저장소에 올리기, 릴리스 만들기·지우기는 요청이 있을 때만 합니다. 이전 릴리스 정리는 지울 대상을 사용자가 말한 경우에만 합니다(태그는 남깁니다).
