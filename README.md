# CardVision AI

Android Java foundation for a Dobble/Spot It-style picture-matching assistant.

## Implemented
- MediaProjection screen-capture permission flow.
- Foreground screen-capture service that receives frames and logs frame delivery.
- Accessibility-service registration and a button that opens Android's Accessibility settings.
- GitHub Actions workflow to build a debug APK and upload it as an artifact.

## Not implemented yet
- Detection of the BASE and YOUR CARD circles.
- Symbol matching / visual recognition.
- Automatic tap decisions and safe tap execution.

The accessibility service is only registered at this stage. It does not tap anything yet. Recognition must be implemented and tested against the actual game screen before automatic tapping is enabled.

## Build
Pushes to `main` run the Android build workflow. The debug APK is uploaded as the `CardVisionAI-debug-apk` artifact.
