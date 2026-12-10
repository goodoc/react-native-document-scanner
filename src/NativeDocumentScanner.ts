import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export interface Spec extends TurboModule {
  scanDocument(maxPages: number): Promise<string[]>;
  openIdCardCamera(guideText: string): Promise<string | null>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('RNDocumentScanner');
