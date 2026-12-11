#import "RNIdCardCameraViewController.h"

#import <AVFoundation/AVFoundation.h>
#import <CoreImage/CoreImage.h>
#import <Vision/Vision.h>

// 피그마 시안의 촬영 틀 327 x 204
static const CGFloat kFrameAspectRatio = 327.0 / 204.0;
// 틀 넓이 대비 이보다 작게 찾으면 신분증이 아닌 것으로 본다.
static const CGFloat kMinimumCardArea = 0.2;
static const VNConfidence kMinimumCardConfidence = 0.5;
static const CGFloat kHorizontalInset = 24;
static const CGFloat kFrameRadius = 10;
static const CGFloat kCornerLength = 28;
static const CGFloat kCornerWidth = 3;
static const CGFloat kContentGap = 20;
static const CGFloat kCloseSize = 32;
static const CGFloat kShutterSize = 68;
static const CGFloat kShutterRingWidth = 4;

static UIColor *BackgroundColor(void)
{
  return [UIColor colorWithRed:0x16 / 255.0 green:0x18 / 255.0 blue:0x1D / 255.0 alpha:1];
}

static UIFont *PretendardFont(NSString *name, CGFloat size, UIFontWeight fallbackWeight)
{
  return [UIFont fontWithName:name size:size] ?: [UIFont systemFontOfSize:size weight:fallbackWeight];
}

static NSAttributedString *TextWithLineHeight(NSString *text, UIFont *font, CGFloat lineHeight, UIColor *color)
{
  NSMutableParagraphStyle *paragraph = [NSMutableParagraphStyle new];
  paragraph.minimumLineHeight = lineHeight;
  paragraph.maximumLineHeight = lineHeight;
  paragraph.alignment = NSTextAlignmentCenter;
  return [[NSAttributedString alloc] initWithString:text
                                         attributes:@{
                                           NSFontAttributeName : font,
                                           NSForegroundColorAttributeName : color,
                                           NSParagraphStyleAttributeName : paragraph,
                                           NSBaselineOffsetAttributeName : @((lineHeight - font.lineHeight) / 4),
                                         }];
}

// 피그마 ic_close (24 x 24)
static UIImage *CloseIcon(void)
{
  return [[[UIGraphicsImageRenderer alloc] initWithSize:CGSizeMake(24, 24)]
      imageWithActions:^(UIGraphicsImageRendererContext *context) {
        CGFloat points[][2] = {{6.4, 19},  {5, 17.6},  {10.6, 12}, {5, 6.4},   {6.4, 5},   {12, 10.6},
                               {17.6, 5},  {19, 6.4},  {13.4, 12}, {19, 17.6}, {17.6, 19}, {12, 13.4}};
        UIBezierPath *path = [UIBezierPath bezierPath];
        for (int i = 0; i < 12; i++) {
          CGPoint point = CGPointMake(points[i][0], points[i][1]);
          i == 0 ? [path moveToPoint:point] : [path addLineToPoint:point];
        }
        [path closePath];
        [UIColor.whiteColor setFill];
        [path fill];
      }];
}

// 틀 네 모서리의 꺾쇠. 선 두께의 가운데를 따라 그린다.
static UIBezierPath *CornerPath(CGRect frame)
{
  CGFloat inset = kCornerWidth / 2;
  CGFloat radius = kFrameRadius - inset;
  CGFloat minX = CGRectGetMinX(frame), minY = CGRectGetMinY(frame);
  CGFloat maxX = CGRectGetMaxX(frame), maxY = CGRectGetMaxY(frame);
  UIBezierPath *path = [UIBezierPath bezierPath];

  [path moveToPoint:CGPointMake(minX + inset, minY + kCornerLength)];
  [path addArcWithCenter:CGPointMake(minX + kFrameRadius, minY + kFrameRadius) radius:radius startAngle:M_PI endAngle:M_PI * 1.5 clockwise:YES];
  [path addLineToPoint:CGPointMake(minX + kCornerLength, minY + inset)];

  [path moveToPoint:CGPointMake(maxX - kCornerLength, minY + inset)];
  [path addArcWithCenter:CGPointMake(maxX - kFrameRadius, minY + kFrameRadius) radius:radius startAngle:M_PI * 1.5 endAngle:M_PI * 2 clockwise:YES];
  [path addLineToPoint:CGPointMake(maxX - inset, minY + kCornerLength)];

  [path moveToPoint:CGPointMake(maxX - inset, maxY - kCornerLength)];
  [path addArcWithCenter:CGPointMake(maxX - kFrameRadius, maxY - kFrameRadius) radius:radius startAngle:0 endAngle:M_PI * 0.5 clockwise:YES];
  [path addLineToPoint:CGPointMake(maxX - kCornerLength, maxY - inset)];

  [path moveToPoint:CGPointMake(minX + kCornerLength, maxY - inset)];
  [path addArcWithCenter:CGPointMake(minX + kFrameRadius, maxY - kFrameRadius) radius:radius startAngle:M_PI * 0.5 endAngle:M_PI clockwise:YES];
  [path addLineToPoint:CGPointMake(minX + inset, maxY - kCornerLength)];
  return path;
}

@interface RNIdCardCameraViewController () <AVCapturePhotoCaptureDelegate>
@end

@implementation RNIdCardCameraViewController {
  NSString *_titleText;
  NSString *_descriptionText;
  RNIdCardCameraCompletion _completion;
  AVCaptureSession *_session;
  AVCapturePhotoOutput *_photoOutput;
  AVCaptureVideoPreviewLayer *_previewLayer;
  dispatch_queue_t _sessionQueue;
  CAShapeLayer *_backgroundLayer;
  CAShapeLayer *_cornerLayer;
  UILabel *_titleLabel;
  UILabel *_descriptionLabel;
  UIButton *_shutterButton;
  UIButton *_closeButton;
  UIActivityIndicatorView *_spinner;
}

- (instancetype)initWithTitle:(NSString *)title
                  description:(NSString *)description
                   completion:(RNIdCardCameraCompletion)completion
{
  if (self = [super initWithNibName:nil bundle:nil]) {
    _titleText = [title copy];
    _descriptionText = [description copy];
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

- (UIStatusBarStyle)preferredStatusBarStyle
{
  return UIStatusBarStyleLightContent;
}

- (void)viewDidLoad
{
  [super viewDidLoad];
  self.view.backgroundColor = BackgroundColor();

  _session = [AVCaptureSession new];
  _session.sessionPreset = AVCaptureSessionPresetPhoto;
  _previewLayer = [AVCaptureVideoPreviewLayer layerWithSession:_session];
  _previewLayer.videoGravity = AVLayerVideoGravityResizeAspectFill;
  [self.view.layer addSublayer:_previewLayer];

  // 틀 바깥은 배경색으로 가려 틀 안에만 카메라가 보인다.
  _backgroundLayer = [CAShapeLayer layer];
  _backgroundLayer.fillRule = kCAFillRuleEvenOdd;
  _backgroundLayer.fillColor = BackgroundColor().CGColor;
  [self.view.layer addSublayer:_backgroundLayer];

  _cornerLayer = [CAShapeLayer layer];
  _cornerLayer.fillColor = UIColor.clearColor.CGColor;
  _cornerLayer.strokeColor = UIColor.whiteColor.CGColor;
  _cornerLayer.lineWidth = kCornerWidth;
  [self.view.layer addSublayer:_cornerLayer];

  _titleLabel = [UILabel new];
  _titleLabel.numberOfLines = 0;
  _titleLabel.attributedText = TextWithLineHeight(_titleText, PretendardFont(@"Pretendard-SemiBold", 20, UIFontWeightSemibold), 30, UIColor.whiteColor);
  [self.view addSubview:_titleLabel];

  _descriptionLabel = [UILabel new];
  _descriptionLabel.numberOfLines = 0;
  _descriptionLabel.attributedText = TextWithLineHeight(_descriptionText,
                                                        PretendardFont(@"Pretendard-Regular", 13, UIFontWeightRegular),
                                                        20,
                                                        [UIColor colorWithWhite:1 alpha:0.7]);
  [self.view addSubview:_descriptionLabel];

  _shutterButton = [UIButton buttonWithType:UIButtonTypeCustom];
  _shutterButton.backgroundColor = [UIColor colorWithWhite:1 alpha:0.4];
  _shutterButton.layer.cornerRadius = kShutterSize / 2;
  CALayer *shutterInner = [CALayer layer];
  shutterInner.backgroundColor = UIColor.whiteColor.CGColor;
  shutterInner.frame = CGRectInset(CGRectMake(0, 0, kShutterSize, kShutterSize), kShutterRingWidth, kShutterRingWidth);
  shutterInner.cornerRadius = kShutterSize / 2 - kShutterRingWidth;
  [_shutterButton.layer addSublayer:shutterInner];
  _shutterButton.accessibilityLabel = @"촬영";
  [_shutterButton addTarget:self action:@selector(handlePressShutter) forControlEvents:UIControlEventTouchUpInside];
  [self.view addSubview:_shutterButton];

  _closeButton = [UIButton buttonWithType:UIButtonTypeCustom];
  [_closeButton setImage:CloseIcon() forState:UIControlStateNormal];
  _closeButton.accessibilityLabel = @"닫기";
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
  _previewLayer.frame = bounds;

  CGRect frame = [self cardFrame];
  UIBezierPath *background = [UIBezierPath bezierPathWithRect:bounds];
  [background appendPath:[UIBezierPath bezierPathWithRoundedRect:frame cornerRadius:kFrameRadius]];
  _backgroundLayer.path = background.CGPath;
  _backgroundLayer.frame = bounds;
  _cornerLayer.path = CornerPath(frame).CGPath;
  _cornerLayer.frame = bounds;

  CGFloat textWidth = CGRectGetWidth(frame);
  CGFloat titleHeight = [_titleLabel sizeThatFits:CGSizeMake(textWidth, CGFLOAT_MAX)].height;
  CGFloat descriptionHeight = [_descriptionLabel sizeThatFits:CGSizeMake(textWidth, CGFLOAT_MAX)].height;
  _titleLabel.frame = CGRectMake(kHorizontalInset, CGRectGetMinY(frame) - kContentGap - titleHeight, textWidth, titleHeight);
  _descriptionLabel.frame = CGRectMake(kHorizontalInset, CGRectGetMaxY(frame) + kContentGap, textWidth, descriptionHeight);

  _shutterButton.frame = CGRectMake((CGRectGetWidth(bounds) - kShutterSize) / 2, [self shutterTop], kShutterSize, kShutterSize);
  _closeButton.frame = CGRectMake(16, self.view.safeAreaInsets.top + 8, kCloseSize, kCloseSize);
  _spinner.center = CGPointMake(CGRectGetMidX(frame), CGRectGetMidY(frame));
}

- (CGFloat)shutterTop
{
  CGFloat bottomPadding = MAX(48, self.view.safeAreaInsets.bottom + 16);
  return CGRectGetHeight(self.view.bounds) - bottomPadding - kShutterSize;
}

// 닫기 버튼 아래부터 촬영 버튼 위까지의 가운데에 제목·틀·설명을 한 덩어리로 둔다.
- (CGRect)cardFrame
{
  CGRect bounds = self.view.bounds;
  CGFloat width = CGRectGetWidth(bounds) - kHorizontalInset * 2;
  CGFloat height = round(width / kFrameAspectRatio);
  CGFloat titleHeight = [_titleLabel sizeThatFits:CGSizeMake(width, CGFLOAT_MAX)].height;
  CGFloat descriptionHeight = [_descriptionLabel sizeThatFits:CGSizeMake(width, CGFLOAT_MAX)].height;
  CGFloat top = self.view.safeAreaInsets.top + 8 + kCloseSize;
  CGFloat bottom = [self shutterTop] - 24;
  CGFloat groupHeight = titleHeight + kContentGap + height + kContentGap + descriptionHeight;
  CGFloat groupTop = top + (bottom - top - groupHeight) / 2;
  return CGRectMake(kHorizontalInset, round(groupTop + titleHeight + kContentGap), width, height);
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
