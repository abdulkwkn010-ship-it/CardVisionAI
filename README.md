# CardVision AI

Android Java prototype for a Dobble/Spot It-style picture-matching assistant.

## Implemented
- MediaProjection screen-capture permission flow and foreground capture service.
- OpenCV frame conversion and visual analysis, throttled to at most 3 frames per second.
- Hough-circle filtering for the two central game cards.
- AKAZE feature extraction and spatial clustering to propose a shared-symbol region.
- Accessibility-service registration and Android settings shortcut.
- GitHub Actions debug APK build.

## Recognition prototype limitations
The analyzer is an experimental visual-feature matcher, not a trained symbol classifier. It was checked offline against a supplied game-video frame: it located the two card circles and produced a feature cluster near the shared pineapple symbol in that frame. This is a useful initial check, not proof that it works reliably across all rounds, symbol rotations, screen sizes, or game animations.

Automatic tapping remains disabled. The candidate must be validated on the user's phone and across multiple rounds before enabling taps. The current APK is a debug build.

## Build
Pushes to `main` run the Android build workflow. The `CardVisionAI-debug-apk` artifact contains the installable debug APK.
