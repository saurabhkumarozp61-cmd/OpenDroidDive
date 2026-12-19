# Services and activities are rooted by the manifest. Wire JSON uses the tree API,
# never reflective field mapping. Keep file/line info for retracing crashes.
-keepattributes SourceFile,LineNumberTable
-keep class org.opendroid.dive.core.ActionSchema { *; }
