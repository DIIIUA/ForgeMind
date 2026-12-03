# Keep serialization and JSCH classes intact for SSH/MCP/LLM JSON parsing
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keepclassmembers class com.forgemind.app.data.model.** { *; }
-keepclassmembers class com.forgemind.app.mcp.** { *; }
-keepclassmembers class com.forgemind.app.setup.** { *; }
-keep class com.jcraft.jsch.** { *; }
# JNI names and native field lookups are part of the terminal's ABI.
-keep class com.termux.terminal.JNI { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
# JSch optional desktop integrations are absent on Android, as in the unminified build:
# Windows Pageant/JNA, desktop Kerberos, junixsocket and optional logging adapters.
-dontwarn com.sun.jna.**
-dontwarn org.ietf.jgss.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.slf4j.**
# TextMate's regex engine has dynamically selected encodings. Preserve this small
# component's initialization and reflective names while optimizing the rest of the app.
-keep class org.joni.** { *; }
-keep class org.jcodings.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn com.tom_roush.pdfbox.**
# R8 8.13.19 merged ForgeIconButton into an unrelated class and emitted a method ART rejects
# (VerifyError "copy-cat2 ... Long (Low Half)"). Keeping the shared controls file stops that merge.
-keep class com.forgemind.app.ui.components.ForgeActionControlsKt { *; }
-keep class com.forgemind.app.ui.components.ForgeKitKt { *; }
# ONNX Runtime JNI resolves TensorInfo, OnnxJavaType, OnnxTensor, MapInfo, SequenceInfo, etc. via FindClass/GetMethodID.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
# SPAKE2 JNI native bindings used by Local ADB wireless pairing.
-keep class io.github.muntashirakon.crypto.spake2.** { *; }
# Google AI Edge LiteRT-LM JNI bindings & model runtime classes.
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
-keep class com.forgemind.app.localai.LiteRtLmBridge { *; }
# Cloudflare-style Code Mode WebView @JavascriptInterface bridge
-keep class com.forgemind.app.agent.codemode.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
