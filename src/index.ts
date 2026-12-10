import NativeDocumentScanner from './NativeDocumentScanner';

export type ScanDocumentOptions = {
  maxPages?: number;
};

// 촬영한 페이지의 file:// URI 배열. 사용자가 취소하면 빈 배열.
export const scanDocument = ({ maxPages = 1 }: ScanDocumentOptions = {}): Promise<string[]> =>
  NativeDocumentScanner.scanDocument(maxPages);
