# Release rules for R8. The libraries Leaf uses ship their own (Room, WorkManager, OkHttp, Coil, coroutines,
# Compose), and AGP keeps what the manifest and the layouts name; these are only what they leave to the app.
# Enum names that are stored (cover art, appearance, 写作台 settings) need no rule: R8 renames the constants,
# never the text their name returns.

# Crash reports (设置 › 关于) keep their line numbers; the build's mapping.txt turns the names back.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
