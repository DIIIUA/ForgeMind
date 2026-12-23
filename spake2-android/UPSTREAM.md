# SPAKE2 native dependency

This module rebuilds the existing libadb SPAKE2 dependency with NDK r28c and
16 KB page alignment; the cryptographic implementation and Java API are unchanged.

- Java/JNI: https://github.com/MuntashirAkon/spake2-java, tag `2.2.1`,
  commit `7615ddd680b990e14513ebb66eac4cb0dbf82464`.
- Native submodule: https://github.com/MuntashirAkon/spake2-c,
  commit `0d15933e5ba3e662cb01245a7ac0dc9fca3eac31`.
- Licenses are preserved in `LICENSE` and `src/main/cpp/spake2-c/LICENSE`,
  and bundled with the app's license assets.

Local changes include the Android Gradle build, linker page alignment and the
Android system random source for pairing. Java owns the native handle. Its
synchronized destroy operation is safe to repeat, including after an error.
The emulator pairing scenario is in app/src/androidTest under TerminalRoutingScenario.
