import NativeDocumentScanner from './NativeDocumentScanner';

export type ScanDocumentOptions = {
  maxPages?: number;
};

export type IdCardCameraOptions = {
  guideText?: string;
};

// 촬영한 페이지의 file:// URI 배열. 사용자가 취소하면 빈 배열.
export const scanDocument = ({ maxPages = 1 }: ScanDocumentOptions = {}): Promise<string[]> =>
  NativeDocumentScanner.scanDocument(maxPages);

// 신분증 가이드 틀이 있는 카메라. 셔터로만 찍고, 틀 영역만 잘라낸 사진의 file:// URI를 돌려준다. 닫으면 null.
export const openIdCardCamera = ({
  guideText = '신분증을 틀에 맞춰 찍어 주세요',
}: IdCardCameraOptions = {}): Promise<string | null> =>
  NativeDocumentScanner.openIdCardCamera(guideText);
