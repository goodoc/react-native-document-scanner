#import "RNDocumentScanner.h"

#import <React/RCTUtils.h>

@implementation RNDocumentScanner {
  RCTPromiseResolveBlock _resolve;
  RCTPromiseRejectBlock _reject;
  NSInteger _maxPages;
}

RCT_EXPORT_MODULE()

- (void)scanDocument:(double)maxPages
             resolve:(RCTPromiseResolveBlock)resolve
              reject:(RCTPromiseRejectBlock)reject
{
  dispatch_async(dispatch_get_main_queue(), ^{
    if (self->_resolve != nil) {
      reject(@"in_progress", @"A scan is already in progress", nil);
      return;
    }
    if (!VNDocumentCameraViewController.isSupported) {
      reject(@"unsupported", @"Document scanning is not supported on this device", nil);
      return;
    }
    UIViewController *presenter = RCTPresentedViewController();
    if (presenter == nil) {
      reject(@"no_view_controller", @"No view controller to present the scanner", nil);
      return;
    }

    self->_resolve = resolve;
    self->_reject = reject;
    self->_maxPages = MAX(1, (NSInteger)maxPages);

    VNDocumentCameraViewController *scanner = [VNDocumentCameraViewController new];
    scanner.delegate = self;
    [presenter presentViewController:scanner animated:YES completion:nil];
  });
}

- (void)documentCameraViewController:(VNDocumentCameraViewController *)controller
                   didFinishWithScan:(VNDocumentCameraScan *)scan
{
  NSMutableArray<NSString *> *uris = [NSMutableArray new];
  NSUInteger count = MIN(scan.pageCount, (NSUInteger)_maxPages);
  for (NSUInteger i = 0; i < count; i++) {
    NSData *data = UIImageJPEGRepresentation([scan imageOfPageAtIndex:i], 0.9);
    NSString *name = [NSString stringWithFormat:@"%@.jpg", NSUUID.UUID.UUIDString];
    NSURL *url = [NSURL fileURLWithPath:[NSTemporaryDirectory() stringByAppendingPathComponent:name]];
    if (data == nil || ![data writeToURL:url atomically:YES]) {
      [self finishWithController:controller error:@"save_failed" message:@"Failed to save scanned page"];
      return;
    }
    [uris addObject:url.absoluteString];
  }
  [self finishWithController:controller result:uris];
}

- (void)documentCameraViewControllerDidCancel:(VNDocumentCameraViewController *)controller
{
  [self finishWithController:controller result:@[]];
}

- (void)documentCameraViewController:(VNDocumentCameraViewController *)controller
                    didFailWithError:(NSError *)error
{
  [self finishWithController:controller error:@"scan_failed" message:error.localizedDescription];
}

- (void)finishWithController:(UIViewController *)controller result:(NSArray *)result
{
  RCTPromiseResolveBlock resolve = _resolve;
  [self clear];
  [controller dismissViewControllerAnimated:YES completion:^{ resolve(result); }];
}

- (void)finishWithController:(UIViewController *)controller error:(NSString *)code message:(NSString *)message
{
  RCTPromiseRejectBlock reject = _reject;
  [self clear];
  [controller dismissViewControllerAnimated:YES completion:^{ reject(code, message, nil); }];
}

- (void)clear
{
  _resolve = nil;
  _reject = nil;
}

- (std::shared_ptr<facebook::react::TurboModule>)getTurboModule:
    (const facebook::react::ObjCTurboModule::InitParams &)params
{
  return std::make_shared<facebook::react::NativeDocumentScannerSpecJSI>(params);
}

@end
