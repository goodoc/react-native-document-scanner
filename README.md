# @goodoc/react-native-document-scanner

신분증·문서 촬영용 React Native Turbo Module입니다. 외부 라이브러리 없이 OS와 Google 공식 SDK(VisionKit, Vision, AVFoundation / ML Kit, CameraX)만 씁니다.

- React Native 0.76 이상, New Architecture 전용
- iOS 13+, Android minSdk 24+ (Google Play 서비스 필요)

npm에 같은 이름의 다른 라이브러리(`react-native-document-scanner`)가 있어 `@goodoc` 스코프를 붙였습니다. 이름만으로 설치하지 말고 아래 GitHub 주소로 설치하세요.

## 설치

```json
"@goodoc/react-native-document-scanner": "https://github.com/goodoc/react-native-document-scanner.git#master"
```

버전 태그 없이 `master`를 바라봅니다. `yarn.lock`이 설치한 시점의 커밋을 고정하므로, `master`에 바뀐 내용을 앱에 받으려면 지웠다가 다시 설치한 뒤 `pod install` 하세요. (`yarn up`은 npm에서 이름을 찾다가 실패하고, 같은 주소로 `yarn add`만 하면 예전 커밋을 그대로 씁니다.)

```bash
yarn remove @goodoc/react-native-document-scanner
yarn add "@goodoc/react-native-document-scanner@https://github.com/goodoc/react-native-document-scanner.git#master"
cd ios && pod install
```

iOS는 `pod install`, `Info.plist`에 `NSCameraUsageDescription`이 있어야 합니다.

## 사용

### 신분증 카메라 `openIdCardCamera`

신분증 모양 가이드 틀이 있는 카메라입니다. 자동 촬영 없이 셔터로만 찍고, 찍은 사진에서 신분증만 잘라 돌려줍니다.

```ts
import { openIdCardCamera } from '@goodoc/react-native-document-scanner';

const uri = await openIdCardCamera(); // file:// URI, 닫으면 null

// 문구만 바꿀 때 (네이티브 빌드 없이 반영)
await openIdCardCamera({
  title: '신분증 뒷면을\n사각형 안에 맞춰 주세요', // 틀 위 제목, \n으로 줄바꿈
  description: '빛이 반사되지 않게 어두운 바닥에 놓고 찍어 주세요', // 틀 아래 안내, 빈 문자열이면 숨김
});
```

화면은 피그마 `[CONNECT] 모바일 앱 DEV` 2-23 신분증 촬영 화면을 따릅니다. 틀 바깥은 배경색으로 가리고 틀 안에만 카메라가 보입니다.

1. 화면의 틀 영역만큼 사진을 자릅니다.
2. 그 안에서 신분증을 찾아 여백을 지웁니다.
   - iOS: Vision 문서 인식으로 네 꼭짓점을 찾아 기울기까지 폅니다.
   - Android: 틀보다 조금 넓은 범위에서 카드의 네 변을 밝기 경계 직선으로 찾아 꼭짓점을 구하고, 기울기까지 폅니다. 꼭짓점을 못 찾으면 ML Kit 물체 인식으로 신분증 영역(똑바른 네모)만 자릅니다.
3. 신분증을 못 찾으면 1번의 틀 영역 사진을 그대로 돌려줍니다.

### 문서 스캐너 `scanDocument`

iOS VisionKit, Android ML Kit Document Scanner 화면을 그대로 띄웁니다. 자동 촬영·안내 문구 등 화면은 바꿀 수 없습니다.

```ts
import { scanDocument } from '@goodoc/react-native-document-scanner';

const uris = await scanDocument({ maxPages: 1 }); // file:// URI 배열, 취소하면 []
```

### 에러 코드

| code | 의미 |
|---|---|
| `unsupported` | 스캔할 수 없는 기기 (iOS 시뮬레이터, Google Play 서비스 없는 Android 등) |
| `in_progress` | 이미 스캔 중이거나 카메라가 열려 있음 |
| `permission_denied` | 카메라 권한 거부 (`openIdCardCamera`) |
| `no_camera` / `capture_failed` | 카메라를 쓸 수 없거나 촬영 실패 (`openIdCardCamera`) |
| `scan_failed` / `save_failed` | 스캔 또는 저장 실패 |
| `no_activity` / `no_view_controller` | 스캐너를 띄울 화면이 없음 |

iOS는 촬영 화면에서 여러 장을 찍을 수 있으며, `maxPages`를 넘는 페이지는 버립니다.
