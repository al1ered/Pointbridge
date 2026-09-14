# Bundled UI dependency

`flatlaf-3.5.4.jar` is the same FlatLaf version used by the local NilwareExecutor project. It was copied without modification from that project's `lib` directory. FlatLaf is licensed under Apache-2.0; license information is included in the JAR. Project: https://github.com/JFormDesigner/FlatLaf

Only the UI dependency is reused. Pointbridge does not depend on NilwareExecutor's application or execution backends.

The main GPU workspace additionally uses LWJGL 3.4.3 (`lwjgl`, `lwjgl-glfw`, `lwjgl-opengl`, `lwjgl-openal` for sound through OpenAL Soft, `lwjgl-stb` for Ogg Vorbis decoding, and their Linux natives), downloaded from Maven Central, and JOML 1.10.8 copied from the local Gradle cache. LWJGL uses a BSD-style license and JOML uses MIT; see the license notices embedded in the distributions and their upstream projects. FlatLaf is used for dialogs and the optional older Swing workspace.
