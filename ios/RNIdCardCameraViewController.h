#import <UIKit/UIKit.h>

NS_ASSUME_NONNULL_BEGIN

// fileURL: 틀 영역만 잘라 저장한 JPEG. 닫으면 nil. error가 있으면 실패.
typedef void (^RNIdCardCameraCompletion)(NSURL *_Nullable fileURL, NSError *_Nullable error);

@interface RNIdCardCameraViewController : UIViewController

- (instancetype)initWithTitle:(NSString *)title
                  description:(NSString *)description
                   completion:(RNIdCardCameraCompletion)completion;

@end

NS_ASSUME_NONNULL_END
