import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export interface Spec extends TurboModule {
  scanDocument(maxPages: number): Promise<string[]>;
  openIdCardCamera(title: string, description: string): Promise<string | null>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('RNDocumentScanner');
