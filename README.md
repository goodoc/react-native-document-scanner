# @goodoc/react-native-document-scanner

iOS VisionKit(`VNDocumentCameraViewController`)과 Android ML Kit Document Scanner를 감싼 React Native Turbo Module입니다.
문서 테두리 인식, 자르기, 기울기 보정은 OS가 해주며, 촬영 화면도 OS가 제공하는 화면을 그대로 씁니다.

- React Native 0.76 이상, New Architecture 전용
- iOS 13+, Android minSdk 24+ (Google Play 서비스 필요)

npm에 같은 이름의 다른 라이브러리(`react-native-document-scanner`)가 있어 `@goodoc` 스코프를 붙였습니다. 이름만으로 설치하지 말고 아래 GitHub 주소로 설치하세요.

## 설치

```json
"@goodoc/react-native-document-scanner": "https://github.com/goodoc/react-native-document-scanner.git#master"
```

버전 태그 없이 `master`를 바라봅니다. `master`에 바뀐 내용을 앱에 받으려면 `yarn up @goodoc/react-native-document-scanner` 후 `pod install` 하세요(`yarn.lock`이 커밋을 고정합니다).

iOS는 `pod install`, `Info.plist`에 `NSCameraUsageDescription`이 있어야 합니다.

## 사용

```ts
import { scanDocument } from '@goodoc/react-native-document-scanner';

const uris = await scanDocument({ maxPages: 1 }); // file:// URI 배열, 취소하면 []
```

### 에러 코드

| code | 의미 |
|---|---|
| `unsupported` | 스캔할 수 없는 기기 (iOS 시뮬레이터, Google Play 서비스 없는 Android 등) |
| `in_progress` | 이미 스캔 중 |
| `scan_failed` / `save_failed` | 스캔 또는 저장 실패 |
| `no_activity` / `no_view_controller` | 스캐너를 띄울 화면이 없음 |

iOS는 촬영 화면에서 여러 장을 찍을 수 있으며, `maxPages`를 넘는 페이지는 버립니다.
