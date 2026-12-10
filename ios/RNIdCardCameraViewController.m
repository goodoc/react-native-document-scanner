#import "RNIdCardCameraViewController.h"

#import <AVFoundation/AVFoundation.h>
#import <CoreImage/CoreImage.h>
#import <Vision/Vision.h>

// 신분증 비율 85.6mm x 54mm
static const CGFloat kCardAspectRatio = 85.6 / 54.0;
// 틀 넓이 대비 이보다 작게 찾으면 신분증이 아닌 것으로 본다.
static const CGFloat kMinimumCardArea = 0.2;
static const VNConfidence kMinimumCardConfidence = 0.5;
static const CGFloat kFrameHorizontalInset = 24;
static const CGFloat kShutterSize = 72;

@interface RNIdCardCameraViewController () <AVCapturePhotoCaptureDelegate>
@end

@implementation RNIdCardCameraViewController {
  NSString *_guideText;
  RNIdCardCameraCompletion _completion;
  AVCaptureSession *_session;
  AVCapturePhotoOutput *_photoOutput;
  AVCaptureVideoPreviewLayer *_previewLayer;
  dispatch_queue_t _sessionQueue;
  CAShapeLayer *_dimLayer;
  CAShapeLayer *_frameLayer;
  UILabel *_guideLabel;
  UIButton *_shutterButton;
  UIButton *_closeButton;
  UIActivityIndicatorView *_spinner;
}

- (instancetype)initWithGuideText:(NSString *)guideText completion:(RNIdCardCameraCompletion)completion
{
  if (self = [super initWithNibName:nil bundle:nil]) {
    _guideText = [guideText copy];
    _completion = [completion copy];
    _sessionQueue = dispatch_queue_create("com.goodoc.documentscanner.camera", DISPATCH_QUEUE_SERIAL);
    self.modalPresentationStyle = UIModalPresentationFullScreen;
  }
  return self;
}

- (UIInterfaceOrientationMask)supportedInterfaceOrientations
{
  return UIInterfaceOrientationMaskPortrait;
}

- (BOOL)prefersStatusBarHidden
{
  return YES;
}

- (void)viewDidLoad
{
  [super viewDidLoad];
  self.view.backgroundColor = UIColor.blackColor;

  _session = [AVCaptureSession new];
  _session.sessionPreset = AVCaptureSessionPresetPhoto;
  _previewLayer = [AVCaptureVideoPreviewLayer layerWithSession:_session];
  _previewLayer.videoGravity = AVLayerVideoGravityResizeAspectFill;
  [self.view.layer addSublayer:_previewLayer];

  _dimLayer = [CAShapeLayer layer];
  _dimLayer.fillRule = kCAFillRuleEvenOdd;
  _dimLayer.fillColor = [UIColor colorWithWhite:0 alpha:0.6].CGColor;
  [self.view.layer addSublayer:_dimLayer];

  _frameLayer = [CAShapeLayer layer];
  _frameLayer.fillColor = UIColor.clearColor.CGColor;
  _frameLayer.strokeColor = UIColor.whiteColor.CGColor;
  _frameLayer.lineWidth = 2;
  [self.view.layer addSublayer:_frameLayer];

  _guideLabel = [UILabel new];
  _guideLabel.text = _guideText;
  _guideLabel.textColor = UIColor.whiteColor;
  _guideLabel.font = [UIFont systemFontOfSize:16 weight:UIFontWeightSemibold];
  _guideLabel.textAlignment = NSTextAlignmentCenter;
  _guideLabel.numberOfLines = 0;
  [self.view addSubview:_guideLabel];

  _shutterButton = [UIButton buttonWithType:UIButtonTypeCustom];
  _shutterButton.backgroundColor = UIColor.whiteColor;
  _shutterButton.layer.cornerRadius = kShutterSize / 2;
  _shutterButton.layer.borderWidth = 4;
  _shutterButton.layer.borderColor = [UIColor colorWithWhite:1 alpha:0.4].CGColor;
  _shutterButton.accessibilityLabel = @"촬영";
  [_shutterButton addTarget:self action:@selector(handlePressShutter) forControlEvents:UIControlEventTouchUpInside];
  [self.view addSubview:_shutterButton];

  _closeButton = [UIButton buttonWithType:UIButtonTypeSystem];
  [_closeButton setTitle:@"닫기" forState:UIControlStateNormal];
  [_closeButton setTitleColor:UIColor.whiteColor forState:UIControlStateNormal];
  _closeButton.titleLabel.font = [UIFont systemFontOfSize:16 weight:UIFontWeightMedium];
  [_closeButton addTarget:self action:@selector(handlePressClose) forControlEvents:UIControlEventTouchUpInside];
  [self.view addSubview:_closeButton];

  _spinner = [[UIActivityIndicatorView alloc] initWithActivityIndicatorStyle:UIActivityIndicatorViewStyleLarge];
  _spinner.color = UIColor.whiteColor;
  _spinner.hidesWhenStopped = YES;
  [self.view addSubview:_spinner];

  dispatch_async(_sessionQueue, ^{
    [self configureSession];
  });
}

- (void)configureSession
{
  AVCaptureDevice *device = [AVCaptureDevice defaultDeviceWithDeviceType:AVCaptureDeviceTypeBuiltInWideAngleCamera
                                                               mediaType:AVMediaTypeVideo
                                                                position:AVCaptureDevicePositionBack];
  NSError *error = nil;
  AVCaptureDeviceInput *input = device ? [AVCaptureDeviceInput deviceInputWithDevice:device error:&error] : nil;
  AVCapturePhotoOutput *output = [AVCapturePhotoOutput new];

  [_session beginConfiguration];
  BOOL ready = input != nil && [_session canAddInput:input] && [_session canAddOutput:output];
  if (ready) {
    [_session addInput:input];
    [_session addOutput:output];
    _photoOutput = output;
  }
  [_session commitConfiguration];

  if (!ready) {
    dispatch_async(dispatch_get_main_queue(), ^{
      [self finishWithURL:nil error:[self errorWithCode:@"no_camera" message:@"Camera is not available"]];
    });
    return;
  }
  [_session startRunning];
}

- (void)viewDidLayoutSubviews
{
  [super viewDidLayoutSubviews];
  CGRect bounds = self.view.bounds;
  UIEdgeInsets safe = self.view.safeAreaInsets;
  _previewLayer.frame = bounds;

  CGRect frame = [self cardFrame];
  UIBezierPath *dim = [UIBezierPath bezierPathWithRect:bounds];
  [dim appendPath:[UIBezierPath bezierPathWithRoundedRect:frame cornerRadius:12]];
  _dimLayer.path = dim.CGPath;
  _dimLayer.frame = bounds;
  _frameLayer.path = [UIBezierPath bezierPathWithRoundedRect:frame cornerRadius:12].CGPath;
  _frameLayer.frame = bounds;

  CGFloat labelWidth = CGRectGetWidth(bounds) - kFrameHorizontalInset * 2;
  CGSize labelSize = [_guideLabel sizeThatFits:CGSizeMake(labelWidth, CGFLOAT_MAX)];
  _guideLabel.frame = CGRectMake(kFrameHorizontalInset, CGRectGetMinY(frame) - 24 - labelSize.height, labelWidth, labelSize.height);

  _shutterButton.frame = CGRectMake((CGRectGetWidth(bounds) - kShutterSize) / 2,
                                    CGRectGetHeight(bounds) - safe.bottom - 32 - kShutterSize,
                                    kShutterSize,
                                    kShutterSize);
  _closeButton.frame = CGRectMake(16, MAX(safe.top, 16) + 8, 60, 44);
  _spinner.center = CGPointMake(CGRectGetMidX(frame), CGRectGetMidY(frame));
}

// 화면 가운데보다 조금 위에 둔다.
- (CGRect)cardFrame
{
  CGRect bounds = self.view.bounds;
  CGFloat width = CGRectGetWidth(bounds) - kFrameHorizontalInset * 2;
  CGFloat height = width / kCardAspectRatio;
  return CGRectMake(kFrameHorizontalInset, (CGRectGetHeight(bounds) - height) / 2 - 40, width, height);
}

- (void)handlePressClose
{
  [self finishWithURL:nil error:nil];
}

- (void)handlePressShutter
{
  if (_photoOutput == nil) return;
  _shutterButton.enabled = NO;
  [_spinner startAnimating];
  AVCapturePhotoSettings *settings = [AVCapturePhotoSettings photoSettingsWithFormat:@{AVVideoCodecKey : AVVideoCodecTypeJPEG}];
  [_photoOutput capturePhotoWithSettings:settings delegate:self];
}

- (void)captureOutput:(AVCapturePhotoOutput *)output
    didFinishProcessingPhoto:(AVCapturePhoto *)photo
                       error:(NSError *)error
{
  NSData *data = error == nil ? photo.fileDataRepresentation : nil;
  dispatch_async(dispatch_get_main_queue(), ^{
    if (error != nil) {
      [self finishWithURL:nil error:error];
      return;
    }
    [self saveCroppedPhotoData:data viewSize:self.view.bounds.size frame:[self cardFrame]];
  });
}

- (void)saveCroppedPhotoData:(NSData *)data viewSize:(CGSize)viewSize frame:(CGRect)frame
{
  dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
    UIImage *image = data ? [UIImage imageWithData:data] : nil;
    UIImage *framed = image ? [self cropImage:image toFrame:frame inViewSize:viewSize] : nil;
    UIImage *card = framed ? ([self extractCardFromImage:framed] ?: framed) : nil;
    NSData *jpeg = card ? UIImageJPEGRepresentation(card, 0.9) : nil;
    NSURL *url = [NSURL fileURLWithPath:[NSTemporaryDirectory()
                                            stringByAppendingPathComponent:[NSString stringWithFormat:@"%@.jpg", NSUUID.UUID.UUIDString]]];
    BOOL saved = jpeg != nil && [jpeg writeToURL:url atomically:YES];
    dispatch_async(dispatch_get_main_queue(), ^{
      if (saved) {
        [self finishWithURL:url error:nil];
      } else {
        [self finishWithURL:nil error:[self errorWithCode:@"save_failed" message:@"Failed to save photo"]];
      }
    });
  });
}

// 미리보기는 aspect fill이라 화면에 보이는 영역이 사진의 가운데 부분이다.
// 사진을 바로 세운 뒤, 화면의 틀 좌표를 사진 좌표로 바꿔 자른다.
- (UIImage *)cropImage:(UIImage *)image toFrame:(CGRect)frame inViewSize:(CGSize)viewSize
{
  UIGraphicsImageRendererFormat *format = [UIGraphicsImageRendererFormat defaultFormat];
  format.scale = 1;
  UIImage *upright = [[[UIGraphicsImageRenderer alloc] initWithSize:image.size format:format]
      imageWithActions:^(UIGraphicsImageRendererContext *context) {
        [image drawInRect:CGRectMake(0, 0, image.size.width, image.size.height)];
      }];

  CGSize imageSize = upright.size;
  CGFloat scale = MAX(viewSize.width / imageSize.width, viewSize.height / imageSize.height);
  CGFloat offsetX = (imageSize.width * scale - viewSize.width) / 2;
  CGFloat offsetY = (imageSize.height * scale - viewSize.height) / 2;
  CGRect cropRect = CGRectMake((CGRectGetMinX(frame) + offsetX) / scale,
                               (CGRectGetMinY(frame) + offsetY) / scale,
                               CGRectGetWidth(frame) / scale,
                               CGRectGetHeight(frame) / scale);
  cropRect = CGRectIntegral(CGRectIntersection(cropRect, CGRectMake(0, 0, imageSize.width, imageSize.height)));

  CGImageRef cropped = CGImageCreateWithImageInRect(upright.CGImage, cropRect);
  if (cropped == NULL) return upright;
  UIImage *result = [UIImage imageWithCGImage:cropped];
  CGImageRelease(cropped);
  return result;
}

// 틀 안에서 신분증 테두리를 찾아 여백을 지우고 기울기를 편다. 못 찾으면 nil.
- (nullable UIImage *)extractCardFromImage:(UIImage *)image
{
  CGImageRef cgImage = image.CGImage;
  if (cgImage == NULL) return nil;

  VNImageBasedRequest *request;
  if (@available(iOS 15.0, *)) {
    request = [VNDetectDocumentSegmentationRequest new];
  } else {
    VNDetectRectanglesRequest *rectangles = [VNDetectRectanglesRequest new];
    rectangles.minimumSize = 0.3;
    rectangles.maximumObservations = 1;
    request = rectangles;
  }
  VNImageRequestHandler *handler = [[VNImageRequestHandler alloc] initWithCGImage:cgImage options:@{}];
  if (![handler performRequests:@[ request ] error:nil]) return nil;

  VNRectangleObservation *quad = (VNRectangleObservation *)request.results.firstObject;
  if (![quad isKindOfClass:VNRectangleObservation.class] || quad.confidence < kMinimumCardConfidence) return nil;
  if (CGRectGetWidth(quad.boundingBox) * CGRectGetHeight(quad.boundingBox) < kMinimumCardArea) return nil;

  // Vision과 Core Image 모두 왼쪽 아래가 원점인 0~1 좌표라 크기만 곱하면 된다.
  CIImage *input = [CIImage imageWithCGImage:cgImage];
  CGSize size = input.extent.size;
  CIVector * (^toVector)(CGPoint) = ^(CGPoint p) {
    return [CIVector vectorWithX:p.x * size.width Y:p.y * size.height];
  };
  CIFilter *filter = [CIFilter filterWithName:@"CIPerspectiveCorrection"];
  [filter setValue:input forKey:kCIInputImageKey];
  [filter setValue:toVector(quad.topLeft) forKey:@"inputTopLeft"];
  [filter setValue:toVector(quad.topRight) forKey:@"inputTopRight"];
  [filter setValue:toVector(quad.bottomLeft) forKey:@"inputBottomLeft"];
  [filter setValue:toVector(quad.bottomRight) forKey:@"inputBottomRight"];
  CIImage *output = filter.outputImage;
  if (output == nil) return nil;

  CGImageRef corrected = [[CIContext context] createCGImage:output fromRect:output.extent];
  if (corrected == NULL) return nil;
  UIImage *result = [UIImage imageWithCGImage:corrected];
  CGImageRelease(corrected);
  return result;
}

- (void)finishWithURL:(NSURL *)url error:(NSError *)error
{
  RNIdCardCameraCompletion completion = _completion;
  if (completion == nil) return;
  _completion = nil;
  dispatch_async(_sessionQueue, ^{
    [self->_session stopRunning];
  });
  if (self.presentingViewController == nil) {
    completion(url, error);
    return;
  }
  [self.presentingViewController dismissViewControllerAnimated:YES completion:^{
    completion(url, error);
  }];
}

- (NSError *)errorWithCode:(NSString *)code message:(NSString *)message
{
  return [NSError errorWithDomain:@"RNDocumentScanner" code:0 userInfo:@{NSLocalizedDescriptionKey : message, @"code" : code}];
}

@end
