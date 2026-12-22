# Keep extension namespaced when merging extension DEX files into host apps.
-dontobfuscate
-keep class app.gboard.cafe.runtime.** { *; }
-keep class app.gboard.cafe.runtime.**$* { *; }
-keep class app.gst.morphe.runtime.** { *; }
-keep class app.gst.morphe.runtime.**$* { *; }
