# Keep line numbers for readable crash reports from the field.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Room / Hilt / kotlinx.serialization ship their own consumer rules.

# SQLCipher's native library finds these classes and their fields by name. Renamed or
# removed, the database would not open in a release build and nowhere else.
-keep class net.zetetic.database.** { *; }
