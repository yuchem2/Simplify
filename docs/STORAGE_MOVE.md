# 동기화 저장소 옮기기: iCloud Drive → Google Drive

Android는 Google Drive(앱 전용 공간)로만 동기화해요. Android까지 같은 메모·할 일을 보려면 Mac과 iPhone도 Google Drive로 옮겨야 해요. 이 문서는 그 순서와 되돌리는 방법이에요.

## 미리 알아 둘 것

- 저장소를 바꾸면 그 기기는 첫 동기화 때 **자기 데이터 전체**를 새 저장소에 써요(`DeviceSync.useDrive`). 기기마다 자기 파일을 쓰고 다른 기기 파일을 합쳐 읽기 때문에, 순서를 어떻게 하든 결국 모든 기기의 메모·할 일이 모여요.
- 떠나온 iCloud Drive 폴더(`Simplify Sync`)는 지우지도 고치지도 않아요. 되돌릴 때 그대로 쓸 수 있어요.
- Google Drive 앱 전용 공간은 Google Cloud 프로젝트마다 따로예요. Mac·iPhone·Android 클라이언트가 모두 같은 프로젝트(`474173896051`)에 있어야 서로 보여요.
- **모든 기기가 같은 Google 계정**을 골라야 해요.
- 앱 전용 공간은 Drive 웹 화면에 보이지 않아요. 안에 무엇이 있는지는 앱(Android 확인 화면, A3 이후에는 설정)으로만 볼 수 있어요.

## 0. 준비

1. Mac과 iPhone에서 Simplify를 한 번씩 열어 iCloud Drive 동기화가 끝난 상태로 만들어요(Mac은 설정 › 일반 › 기기 › "다른 기기와 맞추기" 아래가 "방금 맞춤", iPhone은 설정 › 메모·할 일 동기화가 "…에 맞췄어요"로 바뀌면 돼요).
2. **백업**: Mac에서 Simplify를 끄고 아래 두 곳을 다른 폴더로 복사해 둬요.
   - 일기 저장소: `~/Library/Group Containers/RCKK92UBYM.dev.yoom.simplify/Library/Application Support/`의 `Diary.store`, `Diary.store-shm`, `Diary.store-wal` (세 파일을 함께)
   - 동기화 폴더: iCloud Drive에서 골라 둔 폴더 안의 `Simplify Sync` 폴더 통째로
3. Google Drive 앱 전용 공간이 **비어 있는지** 확인해요. 시험하다 남은 파일이 있으면 실제 일기에 섞여 들어와요. (2026-12-10 A2 검증 뒤 비워 두었어요.)

## 1. Mac

설정 › 일반 › 기기 › **고르기…** › Google Drive 아래 계정을 고르거나 **다른 계정으로 로그인…**. 로그인 화면에서 Drive 권한(앱 전용 데이터)을 꼭 체크해요. 몇 초 뒤 "다른 기기와 맞추기" 아래가 "방금 맞춤"으로 바뀌면 이 Mac의 메모·할 일·설정·첨부가 Drive에 올라간 거예요.

## 2. iPhone

설정 › 메모·할 일 동기화 › **Google Drive** › 같은 계정. 첫 동기화에서 Mac이 쓴 파일을 받아 합치고 자기 파일을 써요. 메모·할 일이 전과 같은지 몇 개 열어 봐요.

## 3. Android

설정(A3 이후)에서 Google Drive를 같은 계정으로 연결해요. 처음 연결할 때는 기기에 아무것도 없으니 Mac·iPhone의 데이터를 그대로 받아와요.

## 4. 확인

- 세 기기에서 같은 날의 메모·할 일이 같은지 봐요. 한 기기에서 할 일을 하나 더하고 다른 기기에서 보이면 끝이에요.
- Android 확인 화면의 "Drive 목록"에는 기기마다 `Simplify Sync/<기기 id>/notes.json·todos.json·settings.json`이 하나씩, 첨부는 `Simplify Sync/Attachments/` 아래에 있어요.

## 되돌리기

- **옮긴 뒤 아무 문제 없이 바꾼 내용도 지키고 싶을 때**: 각 기기에서 다시 iCloud Drive 폴더를 골라요. 그 기기가 지금 데이터를 iCloud 폴더에 다시 써요.
- **데이터가 틀어졌을 때**: 모든 기기의 동기화를 끊고(연결 끊기), Mac을 끈 채 0-2에서 복사한 `Diary.store` 세 파일을 제자리에 되돌린 뒤, Mac부터 다시 iCloud Drive 폴더를 골라요. Drive 앱 전용 공간은 비운 뒤에 다시 옮겨요.
